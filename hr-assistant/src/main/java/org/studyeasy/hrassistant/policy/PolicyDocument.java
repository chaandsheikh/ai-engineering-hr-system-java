package org.studyeasy.hrassistant.policy;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

/** One version of a policy document. Nothing is searchable until a publisher has confirmed its details. */
public record PolicyDocument(
        UUID id,
        int companyId,
        String companyName,
        String status, // processing, ready, published, withdrawn, failed
        String failure,
        String fileName,
        String fileKind, // pdf, docx, md
        String sha256,
        int attempts,
        boolean reindex,
        List<String> warnings,
        String suggestedJson,
        String docKey,
        String title,
        String version,
        LocalDate effectiveFrom,
        LocalDate effectiveTo,
        List<String> offices, // empty = all
        List<String> contractTypes, // empty = all
        String audience, // all, hr
        LocalDate supersededFrom,
        UUID supersededBy,
        String embeddingModel,
        int uploadedBy,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt) {}
