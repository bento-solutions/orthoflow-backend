package com.orthoflow.dataimport.presentation;

import com.orthoflow.common.exception.ConflictException;
import com.orthoflow.common.exception.ValidationException;
import com.orthoflow.dataimport.application.DataImportService;
import com.orthoflow.dataimport.application.ImportException;
import com.orthoflow.dataimport.application.ImportKind;
import com.orthoflow.dataimport.application.ImportOptions;
import com.orthoflow.dataimport.application.ImportText;
import com.orthoflow.dataimport.application.ImportViews;
import com.orthoflow.dataimport.application.ImportWorkbooks;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Settings › Import. The file comes with every step (the check, the import, the lines left out): it is read and
 * let go. {@code lang} is the language of the screen, which the messages are written in.
 */
@RestController
@RequestMapping("/imports")
@RequiredArgsConstructor
public class DataImportController {

    private static final long MAX_BYTES = 15L * 1024 * 1024;
    private static final MediaType XLSX = MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");

    private final DataImportService imports;
    private final ImportWorkbooks workbooks;

    @GetMapping("/kinds")
    public List<ImportViews.KindInfo> importKinds(@RequestParam(defaultValue = "fr") String lang) {
        return imports.kinds(ImportText.lang(lang));
    }

    @GetMapping("/template")
    public ResponseEntity<byte[]> importTemplate(@RequestParam ImportKind kind, @RequestParam(defaultValue = "fr") String lang) {
        return workbook(workbooks.template(kind, ImportText.lang(lang)), "vocaldent-" + kind.name().toLowerCase() + ".xlsx");
    }

    @PostMapping(value = "/check", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ImportViews.Check checkImport(@RequestPart("file") MultipartFile file, @RequestPart(name = "options", required = false) ImportOptions options,
                                         @RequestParam(defaultValue = "fr") String lang) {
        return told(lang, () -> imports.check(name(file), bytes(file), options(options), ImportText.lang(lang)));
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ImportViews.Job startImport(@RequestPart("file") MultipartFile file, @RequestPart(name = "options", required = false) ImportOptions options,
                                       @RequestParam(defaultValue = "fr") String lang) {
        return told(lang, () -> imports.start(name(file), bytes(file), options(options)));
    }

    @PostMapping(value = "/problems", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<byte[]> importProblems(@RequestPart("file") MultipartFile file, @RequestPart(name = "options", required = false) ImportOptions options,
                                                 @RequestParam(defaultValue = "fr") String lang) {
        return told(lang, () -> workbook(workbooks.problems(name(file), bytes(file), options(options), ImportText.lang(lang)),
                name(file).replaceFirst("\\.[^.]*$", "") + "-a-corriger.xlsx"));
    }

    @GetMapping
    public List<ImportViews.Job> listImports() {
        return imports.list();
    }

    @GetMapping("/{id}")
    public ImportViews.Job importJob(@PathVariable UUID id) {
        return imports.job(id);
    }

    @PostMapping("/{id}/undo")
    public ImportViews.Job undoImport(@PathVariable UUID id, @RequestParam(defaultValue = "fr") String lang) {
        return told(lang, () -> imports.undo(id));
    }

    private static ImportOptions options(ImportOptions sent) {
        return sent != null ? sent : new ImportOptions(null, null, null, null, null, null, null, null);
    }

    private static String name(MultipartFile file) {
        String name = file.getOriginalFilename();
        return name == null || name.isBlank() ? "liste" : name.replaceAll("^.*[/\\\\]", "").replaceAll("\\p{Cntrl}", "");
    }

    private static byte[] bytes(MultipartFile file) {
        if (file.getSize() > MAX_BYTES) throw new ImportException("tooBig");
        try {
            return file.getBytes();
        } catch (IOException e) {
            throw new ImportException("unreadable");
        }
    }

    /** Says what is wrong in the person's own language; the screen shows it as it comes. */
    private static <T> T told(String lang, Supplier<T> work) {
        try {
            return work.get();
        } catch (ImportException e) {
            String text = ImportText.of(ImportText.lang(lang), e.code(), e.args());
            throw e.code().equals("running") ? new ConflictException(text) : new ValidationException(text);
        }
    }

    private static ResponseEntity<byte[]> workbook(byte[] bytes, String name) {
        return ResponseEntity.ok().contentType(XLSX).header(HttpHeaders.CONTENT_DISPOSITION,
                ContentDisposition.attachment().filename(name, StandardCharsets.UTF_8).build().toString()).body(bytes);
    }
}
