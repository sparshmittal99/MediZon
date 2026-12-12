package com.medizon.service;

import com.medizon.service.HealthSummaryService.Bought;
import com.medizon.service.HealthSummaryService.Day;
import com.medizon.service.HealthSummaryService.DoseRow;
import com.medizon.service.HealthSummaryService.MedLine;
import com.medizon.service.HealthSummaryService.Report;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;
import org.thymeleaf.TemplateEngine;
import org.thymeleaf.spring6.SpringTemplateEngine;
import org.thymeleaf.templatemode.TemplateMode;
import org.thymeleaf.templateresolver.ClassLoaderTemplateResolver;

import javax.imageio.ImageIO;
import java.io.File;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** The PDF attached to the monthly health summary: the month's numbers plus every dose, day by day. */
class HealthSummaryPdfServiceTest {

    private static TemplateEngine engine() {
        ClassLoaderTemplateResolver r = new ClassLoaderTemplateResolver();
        r.setPrefix("templates/");
        r.setSuffix(".html");
        r.setTemplateMode(TemplateMode.HTML);
        r.setCharacterEncoding("UTF-8");
        TemplateEngine e = new SpringTemplateEngine();
        e.setTemplateResolver(r);
        return e;
    }

    /** November 2026: Metformin twice a day, Vitamin D once; a few doses skipped or never marked. */
    private static Report report() {
        List<Day> days = new ArrayList<>();
        int taken = 0, skipped = 0, missed = 0;
        for (LocalDate d = LocalDate.of(2026, 11, 1); d.getMonthValue() == 11; d = d.plusDays(1)) {
            List<DoseRow> rows = new ArrayList<>();
            int n = d.getDayOfMonth();
            String morning = n % 9 == 0 ? "skipped" : "taken";
            String night = n % 7 == 0 ? "missed" : "taken";
            rows.add(new DoseRow("8:00 AM", "Metformin 500 mg", "1 tablet", morning, morning.equals("missed") ? null : "8:0" + (n % 10) + " AM"));
            rows.add(new DoseRow("9:00 AM", "Vitamin D3 60K", "1 capsule", "taken", n == 12 ? "11:40 PM, 13 Nov" : "9:12 AM"));
            rows.add(new DoseRow("9:00 PM", "Metformin 500 mg", "1 tablet", night, night.equals("missed") ? null : "9:15 PM"));
            for (DoseRow r : rows) {
                switch (r.status()) {
                    case "taken" -> taken++;
                    case "skipped" -> skipped++;
                    default -> missed++;
                }
            }
            days.add(new Day(d.format(DateTimeFormatter.ofPattern("EEEE", Locale.ENGLISH)),
                    d.format(DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH)), rows));
        }
        List<MedLine> meds = List.of(
                new MedLine("Metformin 500 mg", "1 tablet", "Twice a day", 53, 3, 4, "6 days left at home, until 18 Dec", true),
                new MedLine("Vitamin D3 60K", "1 capsule", "Every day", 30, 0, 0, "Enough at home for the course", false));
        List<Bought> bought = List.of(new Bought("3 Nov", "Metformin 500 mg", 2, new BigDecimal("136.00")),
                new Bought("21 Nov", "Vitamin D3 60K", 1, new BigDecimal("118.50")));
        return new Report("Asha Mittal", "November 2026", "2026-11", meds, taken, skipped, missed, bought,
                new BigDecimal("254.50"), List.of("Metformin 500 mg"), days, "1 Dec 2026, 9:00 AM");
    }

    @Test
    void rendersEveryDoseDayByDay() throws Exception {
        byte[] pdf = new HealthSummaryPdfService(engine()).render(report());

        assertThat(new String(pdf, 0, 5)).isEqualTo("%PDF-");
        try (PDDocument doc = Loader.loadPDF(pdf)) {
            assertThat(doc.getNumberOfPages()).isGreaterThan(1);
            String text = new PDFTextStripper().getText(doc).replaceAll("\\s+", " ");
            assertThat(text).contains("Monthly Report Summary", "Patient: Asha Mittal", "November 2026",
                    "EVERY DOSE, DAY BY DAY", "Sunday", "1 Nov 2026", "30 Nov 2026", "Not marked", "Skipped",
                    "11:40 PM, 13 Nov", "Metformin 500 mg", "Page 1 of");
            // No branding and no orders: only the patient's medicines
            assertThat(text).doesNotContain("MediZon", "ORDERED", "₹");
            // A look at the pages while developing: mvn test -Dmz.healthPdfPng=path/to/folder
            String dir = System.getProperty("mz.healthPdfPng");
            if (dir != null) {
                for (int i = 0; i < doc.getNumberOfPages(); i++) {
                    ImageIO.write(new PDFRenderer(doc).renderImageWithDPI(i, 100), "png", new File(dir, "health-" + (i + 1) + ".png"));
                }
            }
        }
    }

    @Test
    void emptyMonthStillMakesAPdf() throws Exception {
        Report empty = new Report("Ravi", "November 2026", "2026-11", List.of(), 0, 0, 0, List.of(), BigDecimal.ZERO,
                List.of(), List.of(), "1 Dec 2026, 9:00 AM");
        try (PDDocument doc = Loader.loadPDF(new HealthSummaryPdfService(engine()).render(empty))) {
            assertThat(new PDFTextStripper().getText(doc)).contains("No medicines or dose reminders were recorded for Ravi");
        }
    }

    @Test
    void emailMentionsTheAttachment() {
        org.thymeleaf.context.Context ctx = new org.thymeleaf.context.Context();
        ctx.setVariables(Map.of("r", report(), "firstName", "Sparsh", "baseUrl", "https://example.test",
                "plansUrl", "https://example.test/plans", "settingsUrl", "https://example.test/health-summary", "pdfAttached", true));
        assertThat(engine().process("emails/health-summary", ctx)).contains("Full report attached as a PDF");
    }

    @Test
    void fileNameIsSafeForMail() {
        assertThat(HealthSummaryPdfService.fileName(report())).isEqualTo("Monthly-report-Asha-Mittal-2026-11.pdf");
    }
}
