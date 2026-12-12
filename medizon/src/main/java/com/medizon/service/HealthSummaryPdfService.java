package com.medizon.service;

import com.openhtmltopdf.outputdevice.helper.BaseRendererBuilder;
import com.openhtmltopdf.pdfboxout.PdfRendererBuilder;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.thymeleaf.TemplateEngine;
import org.thymeleaf.context.Context;

import java.io.ByteArrayOutputStream;

/**
 * The monthly health summary as a PDF, attached to its email so it can be shared (with a doctor or family):
 * templates/pdf/health-summary.html, made the same way as the invoice PDF (same fonts), without any branding.
 * It only reads the report's plain values, so it can run anywhere.
 */
@Service
@RequiredArgsConstructor
public class HealthSummaryPdfService {

    private final TemplateEngine templateEngine;

    public byte[] render(HealthSummaryService.Report report) {
        Context ctx = new Context();
        ctx.setVariable("r", report);
        String html = templateEngine.process("pdf/health-summary", ctx);
        try (ByteArrayOutputStream out = new ByteArrayOutputStream(64 * 1024)) {
            PdfRendererBuilder pdf = new PdfRendererBuilder();
            pdf.useFont(() -> InvoicePdfService.font("Figtree-Regular.ttf"), "Figtree", 400, BaseRendererBuilder.FontStyle.NORMAL, true);
            pdf.useFont(() -> InvoicePdfService.font("Figtree-Medium.ttf"), "Figtree", 500, BaseRendererBuilder.FontStyle.NORMAL, true);
            pdf.useFont(() -> InvoicePdfService.font("Figtree-SemiBold.ttf"), "Figtree", 600, BaseRendererBuilder.FontStyle.NORMAL, true);
            pdf.useFont(() -> InvoicePdfService.font("Figtree-Bold.ttf"), "Figtree", 700, BaseRendererBuilder.FontStyle.NORMAL, true);
            pdf.useFont(() -> InvoicePdfService.font("Figtree-ExtraBold.ttf"), "Figtree", 800, BaseRendererBuilder.FontStyle.NORMAL, true);
            pdf.useFont(() -> InvoicePdfService.font("NotoSans-Regular.ttf"), "Noto Sans", 400, BaseRendererBuilder.FontStyle.NORMAL, true);
            pdf.useFont(() -> InvoicePdfService.font("NotoSans-Bold.ttf"), "Noto Sans", 700, BaseRendererBuilder.FontStyle.NORMAL, true);
            pdf.withHtmlContent(html, null);
            pdf.toStream(out);
            pdf.run();
            return out.toByteArray();
        } catch (Exception e) {
            throw new IllegalStateException("Couldn't make the health summary PDF for " + report.person(), e);
        }
    }

    /** "Monthly-report-Asha-2026-11.pdf" */
    public static String fileName(HealthSummaryService.Report report) {
        String who = report.person() == null ? "" : report.person().trim().replaceAll("[^A-Za-z0-9]+", "-").replaceAll("^-+|-+$", "");
        return "Monthly-report-" + (who.isEmpty() ? "" : who + "-") + report.monthKey() + ".pdf";
    }
}
