package com.orthoflow.publicapi.presentation;

import com.orthoflow.common.exception.NotFoundException;
import com.orthoflow.common.tenancy.Tenancy;
import com.orthoflow.publicapi.application.service.PublicLinkService;
import com.orthoflow.publicapi.domain.model.PublicLink;
import com.orthoflow.publicapi.domain.model.PublicLinkPurpose;
import com.orthoflow.storage.application.service.FileService;
import com.orthoflow.storage.domain.model.StoredFile;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;

/**
 * Serves expiring, token-protected PDF documents (Devis, Invoices, Medical Reports,
 * Treatment Plans) linked from automated WhatsApp messages.
 */
@RestController
@RequestMapping("/public/documents")
@RequiredArgsConstructor
public class PublicDocumentController {

    private final PublicLinkService publicLinks;
    private final FileService fileService;
    private final Tenancy tenancy;

    @GetMapping("/{token}")
    public ResponseEntity<InputStreamResource> download(@PathVariable String token) {
        PublicLink link = publicLinks.resolve(token, PublicLinkPurpose.DOCUMENT);
        if (link.getSubjectId() == null) {
            throw new NotFoundException("This link is not valid");
        }
        return tenancy.callAs(link.getPracticeId(), () -> {
            StoredFile file = fileService.require(link.getPracticeId(), link.getSubjectId());
            return ResponseEntity.ok()
                    .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.inline()
                            .filename(file.getOriginalName(), StandardCharsets.UTF_8).build().toString())
                    .header("X-Content-Type-Options", "nosniff")
                    .header(HttpHeaders.CACHE_CONTROL, "private, no-store")
                    .contentType(MediaType.parseMediaType(file.getContentType()))
                    .contentLength(file.getSizeBytes())
                    .body(new InputStreamResource(fileService.open(file)));
        });
    }
}
