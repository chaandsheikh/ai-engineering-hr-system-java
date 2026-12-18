package org.studyeasy.hrassistant.policy;

import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.studyeasy.hrassistant.auth.AuthInterceptor;
import org.studyeasy.hrassistant.auth.CurrentUser;
import org.studyeasy.hrassistant.policy.PolicyStore.Conflict;
import org.studyeasy.hrassistant.policy.PolicyStore.Details;
import org.studyeasy.hrassistant.web.ApiException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Publishing policy documents. Every endpoint asks Horilla, with the caller's own token and on every request,
 * whether the caller may do this; hiding a button in Horilla is not a check. The permission is asked before
 * anything else is read, the body included.
 */
@RestController
@RequestMapping("/v1/policies")
public class PolicyController {

    private static final Logger log = LoggerFactory.getLogger(PolicyController.class);

    static final List<String> CONTRACT_TYPES = List.of("Full-time", "Part-time", "Fixed-term");
    private static final Pattern DOC_KEY = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9._-]{1,39}$");
    private static final Pattern VERSION = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9._-]{0,19}$");
    private static final Pattern CONTROL = Pattern.compile("[\\x00-\\x1f]");
    private static final Set<String> DETAIL_FIELDS = Set.of("doc_key", "title", "version", "effective_from",
            "effective_to", "company_id", "offices", "contract_types", "audience");

    private final PolicyReader reader;
    private final PolicyStore store;
    private final PolicyWorker worker;
    private final PolicySettings settings;
    private final JsonMapper json;

    public PolicyController(PolicyReader reader, PolicyStore store, PolicyWorker worker, PolicySettings settings,
                            JsonMapper json) {
        this.reader = reader;
        this.store = store;
        this.worker = worker;
        this.settings = settings;
        this.json = json;
    }

    // ---- the checks every endpoint starts with ------------------------------------------------------

    static ApiException refuse(int status, String code, String message) {
        return new ApiException(status, Map.of("code", code, "message", message));
    }

    private void needs(CurrentUser user, String permission) {
        if (!reader.hasPermission(user, permission)) {
            log.info("policy refused employee={} needs={}", user.employeeId(), permission);
            throw refuse(403, "forbidden", "You don't have permission to do this.");
        }
    }

    private Reader ownCompany(CurrentUser user) {
        Reader profile = reader.readProfile(user);
        if (profile.companyId() == null) {
            throw refuse(403, "forbidden", "Horilla shows no company for you.");
        }
        return profile;
    }

    private static UUID id(String text) {
        try {
            return UUID.fromString(text);
        } catch (IllegalArgumentException e) {
            throw new ApiException(422, List.of("The document id is not valid."));
        }
    }

    private PolicyDocument document(Reader company, UUID id) {
        return store.get(company.companyId(), id)
                .orElseThrow(() -> refuse(404, "not_found", "That document does not exist."));
    }

    private Map<String, Object> shown(PolicyDocument d) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", d.id().toString());
        out.put("company_id", d.companyId());
        out.put("company_name", d.companyName());
        out.put("failure", d.failure());
        out.put("file_name", d.fileName());
        out.put("warnings", d.warnings());
        out.put("suggested", json.readTree(d.suggestedJson()));
        out.put("doc_key", d.docKey());
        out.put("title", d.title());
        out.put("version", d.version());
        out.put("effective_from", d.effectiveFrom() == null ? null : d.effectiveFrom().toString());
        out.put("effective_to", d.effectiveTo() == null ? null : d.effectiveTo().toString());
        out.put("offices", d.offices());
        out.put("contract_types", d.contractTypes());
        out.put("audience", d.audience());
        out.put("superseded_from", d.supersededFrom() == null ? null : d.supersededFrom().toString());
        out.put("reindex", d.reindex());
        out.put("created_at", d.createdAt().toString());
        out.put("status", store.statusOf(d));
        return out;
    }

    // ---- endpoints ------------------------------------------------------------------------------------

    /** Only for showing or hiding the link. Every other endpoint checks for itself. */
    @GetMapping("/access")
    public Map<String, Object> access(@RequestAttribute(AuthInterceptor.USER) CurrentUser user) {
        return Map.of("can_publish", reader.hasPermission(user, PolicyReader.ADD));
    }

    @GetMapping
    public Map<String, Object> list(@RequestAttribute(AuthInterceptor.USER) CurrentUser user) {
        needs(user, PolicyReader.ADD);
        Reader company = ownCompany(user);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("company", Map.of("id", company.companyId(), "name", company.companyName()));
        out.put("offices", PolicyText.OFFICES);
        out.put("contract_types", CONTRACT_TYPES);
        out.put("can_withdraw", reader.hasPermission(user, PolicyReader.CHANGE));
        out.put("can_delete", reader.hasPermission(user, PolicyReader.DELETE));
        out.put("documents", store.list(company.companyId()).stream().map(this::shown).toList());
        return out;
    }

    /** The raw bytes of one file. Answers at once; processing goes on in the background. */
    @PostMapping
    public Map<String, Object> upload(@RequestAttribute(AuthInterceptor.USER) CurrentUser user,
                                      HttpServletRequest request,
                                      @RequestParam(name = "filename", required = false) String filename)
            throws IOException {
        needs(user, PolicyReader.ADD);
        Reader company = ownCompany(user);
        if (filename == null || filename.isEmpty() || filename.length() > 200) {
            throw new ApiException(422, List.of("filename must have 1 to 200 characters."));
        }
        byte[] data = request.getInputStream().readNBytes(settings.maxBytes() + 1);
        if (data.length > settings.maxBytes()) {
            throw refuse(413, "too_large", "Please choose a file of at most 10 MB.");
        }
        String kind;
        try {
            kind = PolicyFiles.check(filename, data);
        } catch (BadFile e) {
            throw refuse(e.code().equals("unsupported_type") ? 415 : 400, e.code(), e.getMessage());
        }
        String digest = sha256(data);
        var same = store.findSameFile(company.companyId(), digest);
        if (same.isPresent()) {
            return withFlag(shown(same.get()), true);
        }
        PolicyDocument draft = new PolicyDocument(UUID.randomUUID(), company.companyId(), company.companyName(),
                "processing", null, filename, kind, digest, 0, false, List.of(), "{}", null, null, null, null, null,
                List.of(), List.of(), "all", null, null, null, user.employeeId(), null, null);
        Path file = PolicyWorker.filePath(settings.filesDir(), draft);
        Files.createDirectories(file.getParent());
        Files.write(file, data);
        boolean added;
        try {
            added = store.addUpload(draft, user.employeeId());
        } catch (RuntimeException e) {
            Files.deleteIfExists(file);
            throw e;
        }
        if (!added) { // the same file, uploaded twice at once
            Files.deleteIfExists(file);
            return withFlag(shown(store.findSameFile(company.companyId(), digest).orElseThrow()), true);
        }
        worker.wake();
        return withFlag(shown(store.get(company.companyId(), draft.id()).orElseThrow()), false);
    }

    @GetMapping("/{id}")
    public Map<String, Object> details(@RequestAttribute(AuthInterceptor.USER) CurrentUser user,
                                       @PathVariable("id") String idText) {
        needs(user, PolicyReader.ADD);
        Reader company = ownCompany(user);
        UUID id = id(idText);
        Map<String, Object> out = shown(document(company, id));
        out.put("sections", store.sectionsOf(id));
        out.put("audit", store.auditOf(id));
        return out;
    }

    @PostMapping("/{id}/publish")
    public Map<String, Object> publish(@RequestAttribute(AuthInterceptor.USER) CurrentUser user,
                                       HttpServletRequest request, @PathVariable("id") String idText)
            throws IOException {
        needs(user, PolicyReader.ADD);
        Reader company = ownCompany(user);
        UUID id = id(idText);
        // Read by hand, so that permission is checked before the body is.
        JsonNode body;
        try {
            body = json.readTree(request.getInputStream().readNBytes(16_384));
        } catch (RuntimeException e) {
            throw invalid(Set.of("body"));
        }
        Details details = details(body, company);
        document(company, id);
        try {
            PolicyDocument published = store.publish(company.companyId(), id, user.employeeId(), details);
            log.info("policy published id={} employee={}", id, user.employeeId());
            return shown(published);
        } catch (Conflict e) {
            throw refuse(409, "conflict", e.getMessage());
        }
    }

    @PostMapping("/{id}/reindex")
    public Map<String, Object> reindex(@RequestAttribute(AuthInterceptor.USER) CurrentUser user,
                                       @PathVariable("id") String idText) {
        needs(user, PolicyReader.ADD);
        Reader company = ownCompany(user);
        UUID id = id(idText);
        document(company, id);
        try {
            PolicyDocument fresh = store.reindex(company.companyId(), id, user.employeeId());
            worker.wake();
            return shown(fresh);
        } catch (Conflict e) {
            throw refuse(409, "conflict", e.getMessage());
        }
    }

    @PostMapping("/{id}/withdraw")
    public Map<String, Object> withdraw(@RequestAttribute(AuthInterceptor.USER) CurrentUser user,
                                        @PathVariable("id") String idText) {
        needs(user, PolicyReader.CHANGE);
        Reader company = ownCompany(user);
        UUID id = id(idText);
        document(company, id);
        try {
            PolicyDocument fresh = store.withdraw(company.companyId(), id, user.employeeId());
            log.info("policy withdrawn id={} employee={}", id, user.employeeId());
            return shown(fresh);
        } catch (Conflict e) {
            throw refuse(409, "conflict", e.getMessage());
        }
    }

    @DeleteMapping("/{id}")
    public Map<String, Object> remove(@RequestAttribute(AuthInterceptor.USER) CurrentUser user,
                                      @PathVariable("id") String idText) throws IOException {
        needs(user, PolicyReader.DELETE);
        Reader company = ownCompany(user);
        UUID id = id(idText);
        document(company, id);
        PolicyDocument gone = store.remove(company.companyId(), id, user.employeeId());
        Files.deleteIfExists(PolicyWorker.filePath(settings.filesDir(), gone));
        log.info("policy deleted id={} employee={}", id, user.employeeId());
        return Map.of("deleted", true);
    }

    // ---- the details a publisher confirms ----------------------------------------------------------------

    /** Checks every field; the answer names the wrong ones, never the values. */
    private Details details(JsonNode body, Reader company) {
        Set<String> wrong = new LinkedHashSet<>();
        if (body == null || !body.isObject()) {
            throw invalid(Set.of("body"));
        }
        body.propertyNames().forEach(name -> {
            if (!DETAIL_FIELDS.contains(name)) {
                wrong.add(name);
            }
        });
        String docKey = text(body, "doc_key", wrong, DOC_KEY);
        String title = text(body, "title", wrong, null);
        if (title != null && (title.isEmpty() || title.length() > 200 || CONTROL.matcher(title).find())) {
            wrong.add("title");
            title = null;
        }
        String version = text(body, "version", wrong, VERSION);
        LocalDate from = date(body, "effective_from", false, wrong);
        LocalDate to = date(body, "effective_to", true, wrong);
        List<String> offices = list(body, "offices", PolicyText.OFFICES, wrong);
        List<String> types = list(body, "contract_types", CONTRACT_TYPES, wrong);
        String audience = text(body, "audience", wrong, null);
        if (audience != null && !List.of("all", "hr").contains(audience)) {
            wrong.add("audience");
        }
        JsonNode companyId = body.path("company_id");
        if (!companyId.isInt()) {
            wrong.add("company_id");
        }
        if (from != null && to != null && to.isBefore(from) && wrong.isEmpty()) {
            wrong.add("dates");
        }
        if (!wrong.isEmpty()) {
            throw invalid(wrong);
        }
        if (companyId.asInt() != company.companyId()) {
            throw refuse(403, "forbidden", "You can publish only for your own company.");
        }
        return new Details(docKey, title, version, from, to, offices, types, audience);
    }

    private static ApiException invalid(Set<String> wrong) {
        List<String> names = new ArrayList<>(wrong);
        java.util.Collections.sort(names);
        return refuse(422, "invalid_details", "Please check: " + String.join(", ", names) + ".");
    }

    private static String text(JsonNode body, String field, Set<String> wrong, Pattern pattern) {
        JsonNode node = body.path(field);
        if (!node.isString()) {
            wrong.add(field);
            return null;
        }
        String value = node.asString().strip();
        if (pattern != null && !pattern.matcher(value).matches()) {
            wrong.add(field);
            return null;
        }
        return value;
    }

    private static LocalDate date(JsonNode body, String field, boolean optional, Set<String> wrong) {
        JsonNode node = body.path(field);
        if (optional && (node.isMissingNode() || node.isNull())) {
            return null;
        }
        try {
            if (node.isString()) {
                return LocalDate.parse(node.asString().strip());
            }
        } catch (DateTimeParseException e) {
            // falls through
        }
        wrong.add(field);
        return null;
    }

    private static List<String> list(JsonNode body, String field, List<String> allowed, Set<String> wrong) {
        JsonNode node = body.path(field);
        if (node.isMissingNode()) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        if (node.isArray()) {
            for (JsonNode item : node) {
                if (item.isString() && allowed.contains(item.asString())) {
                    out.add(item.asString());
                } else {
                    wrong.add(field);
                    return List.of();
                }
            }
            return out;
        }
        wrong.add(field);
        return List.of();
    }

    private static Map<String, Object> withFlag(Map<String, Object> shown, boolean already) {
        shown.put("already_uploaded", already);
        return shown;
    }

    private static String sha256(byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
