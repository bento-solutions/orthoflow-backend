package com.orthoflow.dataimport.application;

import com.orthoflow.dataimport.application.DataImportService.Reading;
import com.orthoflow.dataimport.application.Draft.Status;
import lombok.RequiredArgsConstructor;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.FillPatternType;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.IndexedColors;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.util.CellRangeAddressList;
import org.apache.poi.xssf.usermodel.XSSFSheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.stereotype.Component;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/** The Excel files the import hands out: an empty list to fill in, and the lines that were left out with the reason. */
@Component
@RequiredArgsConstructor
public class ImportWorkbooks {

    private final DataImportService imports;

    /** A list to fill in: the titles, columns that keep the zero of a phone number, and a sheet that explains. */
    public byte[] template(ImportKind kind, String lang) {
        KindImporter importer = imports.importer(kind);
        Set<String> reserved = importer.reserved();
        List<Column> columns = new ArrayList<>();
        List<String> examples = new ArrayList<>();
        for (int i = 0; i < importer.example().size(); i++) {
            Column c = importer.columns().get(i);
            if (reserved.contains(c.key()) || c.key().equals("fullName")) continue;
            columns.add(c);
            examples.add(importer.example().get(i));
        }
        try (XSSFWorkbook book = new XSSFWorkbook()) {
            CellStyle title = title(book), text = book.createCellStyle();
            // Everything is text: Excel then changes neither a phone number nor a date.
            text.setDataFormat(book.createDataFormat().getFormat("@"));
            XSSFSheet list = book.createSheet(sheetName(kind, lang));
            list.setRightToLeft("ar".equals(lang));
            Row titles = list.createRow(0);
            for (int i = 0; i < columns.size(); i++) {
                Column c = columns.get(i);
                titles.createCell(i).setCellValue(c.label(lang) + (c.required() ? " *" : ""));
                titles.getCell(i).setCellStyle(title);
                list.setDefaultColumnStyle(i, text);
                list.setColumnWidth(i, Math.max(16, c.label(lang).length() + 4) * 256);
                if (c.key().equals("gender")) {
                    var helper = list.getDataValidationHelper();
                    var choice = helper.createValidation(helper.createExplicitListConstraint(new String[] {"F", "M"}), new CellRangeAddressList(1, 5000, i, i));
                    choice.setShowErrorBox(false);
                    list.addValidationData(choice);
                }
            }
            list.createFreezePane(0, 1);

            XSSFSheet help = book.createSheet(ImportText.of(lang, "helpSheet"));
            help.setRightToLeft("ar".equals(lang));
            int row = 0;
            for (String line : List.of("help1", "help2", "help3")) help.createRow(row++).createCell(0).setCellValue(ImportText.of(lang, line));
            row++;
            help.createRow(row).createCell(1).setCellValue(ImportText.of(lang, "example"));
            help.getRow(row++).getCell(1).setCellStyle(title);
            for (int i = 0; i < columns.size(); i++) {
                Row r = help.createRow(row++);
                r.createCell(0).setCellValue(columns.get(i).label(lang) + (columns.get(i).required() ? " *" : ""));
                r.createCell(1).setCellValue(examples.get(i));
            }
            help.setColumnWidth(0, 34 * 256);
            help.setColumnWidth(1, 30 * 256);
            return bytes(book);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The lines that cannot be recorded, as they are in the file, with why: to fix in Excel and drop in again. */
    public byte[] problems(String fileName, byte[] file, ImportOptions options, String lang) {
        Reading r = imports.read(fileName, file, options);
        List<Recognizer.Found> columns = r.found().columns();
        try (XSSFWorkbook book = new XSSFWorkbook()) {
            CellStyle title = title(book);
            XSSFSheet sheet = book.createSheet(sheetName(r.importer().kind(), lang));
            sheet.setRightToLeft("ar".equals(lang));
            Row titles = sheet.createRow(0);
            for (int i = 0; i < columns.size(); i++) {
                Recognizer.Found c = columns.get(i);
                String name = !c.title().isBlank() ? c.title() : r.importer().columns().stream().filter(f -> f.key().equals(c.key())).map(f -> f.label(lang)).findFirst().orElse("");
                titles.createCell(i).setCellValue(name);
            }
            titles.createCell(columns.size()).setCellValue(ImportText.of(lang, "why"));
            titles.forEach(c -> c.setCellStyle(title));
            int row = 1;
            for (Draft d : r.drafts()) {
                if (d.status() != Status.PROBLEM) continue;
                Row line = sheet.createRow(row++);
                for (int i = 0; i < columns.size(); i++) line.createCell(i).setCellValue(d.line().cell(columns.get(i).index()));
                line.createCell(columns.size()).setCellValue(d.issues().stream().filter(Draft.Issue::blocking).map(p -> ImportText.of(lang, p.code(), p.args()))
                        .collect(Collectors.joining(". ")));
            }
            for (int i = 0; i <= columns.size(); i++) sheet.setColumnWidth(i, (i == columns.size() ? 60 : 20) * 256);
            sheet.createFreezePane(0, 1);
            return bytes(book);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static String sheetName(ImportKind kind, String lang) {
        int i = "en".equals(lang) ? 1 : "ar".equals(lang) ? 2 : 0;
        return (switch (kind) {
            case PATIENTS -> List.of("Patients", "Patients", "المرضى");
            case APPOINTMENTS -> List.of("Rendez-vous", "Appointments", "المواعيد");
            case TREATMENTS -> List.of("Tarifs", "Price list", "الأسعار");
            case STOCK -> List.of("Stock", "Stock", "المخزون");
            case SUPPLIERS -> List.of("Fournisseurs", "Suppliers", "الموردون");
        }).get(i);
    }

    private static CellStyle title(XSSFWorkbook book) {
        Font bold = book.createFont();
        bold.setBold(true);
        CellStyle style = book.createCellStyle();
        style.setFont(bold);
        style.setFillForegroundColor(IndexedColors.GREY_25_PERCENT.getIndex());
        style.setFillPattern(FillPatternType.SOLID_FOREGROUND);
        return style;
    }

    private static byte[] bytes(XSSFWorkbook book) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        book.write(out);
        return out.toByteArray();
    }
}
