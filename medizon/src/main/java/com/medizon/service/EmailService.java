package com.medizon.service;

import jakarta.mail.MessagingException;
import jakarta.mail.internet.MimeMessage;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.thymeleaf.TemplateEngine;
import org.thymeleaf.context.Context;

import java.util.Map;

/**
 * Sends transactional emails. Fire-and-forget (@Async). When mail is disabled (MAIL_ENABLED=false)
 * the email is logged — handy in development. Supports both plain-text and rich HTML emails rendered
 * with Thymeleaf templates.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class EmailService {

    /**
     * Who an email comes from. With {@code MAIL_DOMAIN} set (e.g. medizon.dpdns.org) each kind of email has its own
     * address on that domain: orders from store@, returns from return@ and so on. Without it, every email comes from
     * {@code MAIL_FROM} as before.
     */
    public enum Sender {
        STORE("MediZon Store", "store"),
        RETURNS("MediZon Returns", "return"),
        /** Everything about money: payments, MediZon Money and refunds. */
        PAYMENTS("MediZon Payments", "payments"),
        SUPPORT("MediZon Support", "support"),
        /** Prescription reviews, digital prescriptions and the pharmacist's consultation chat. */
        PHARMACIST("MediZon Pharmacist", "pharmacist"),
        NOREPLY("MediZon", "noreply");

        private final String label;
        private final String mailbox;

        Sender(String label, String mailbox) { this.label = label; this.mailbox = mailbox; }

        /** "MediZon Store <store@medizon.dpdns.org>". */
        public String address(String domain) { return label + " <" + mailbox + "@" + domain + ">"; }
    }

    private final ObjectProvider<JavaMailSender> mailSender;
    private final TemplateEngine templateEngine;

    @Value("${medizon.mail.enabled:false}")
    private boolean enabled;

    @Value("${medizon.mail.from:no-reply@medizon.in}")
    private String from;

    @Value("${spring.mail.username:}")
    private String mailUsername;

    @Value("${medizon.mail.domain:}")
    private String mailDomain;

    private static final byte[] LOGO_BYTES = loadLogoBytes();

    private static byte[] loadLogoBytes() {
        try (var is = EmailService.class.getResourceAsStream("/static/images/logo.png")) {
            if (is != null) return is.readAllBytes();
        } catch (Exception ignored) {}
        try (var is = EmailService.class.getResourceAsStream("/static/logo-mark.png")) {
            if (is != null) return is.readAllBytes();
        } catch (Exception ignored) {}
        return new byte[0];
    }

    /**
     * Resolves the "From" address. When configured with a Google account (or any authenticated SMTP user),
     * ensuring the From header matches the authenticated mailbox prevents Gmail / SMTP from rejecting or rewriting.
     */
    private String resolveFrom() {
        if (from != null && !from.isBlank() && !from.contains("no-reply@medizon.in")) {
            return from;
        }
        if (mailUsername != null && !mailUsername.isBlank()) {
            return "MediZon <" + mailUsername + ">";
        }
        return from != null && !from.isBlank() ? from : "MediZon <no-reply@medizon.in>";
    }

    /** The From address for {@code sender}: its own mailbox on MAIL_DOMAIN, else the one MAIL_FROM address. */
    String fromFor(Sender sender) {
        String domain = mailDomain == null ? "" : mailDomain.trim().replaceFirst("^@", "");
        return domain.isEmpty() ? resolveFrom() : sender.address(domain);
    }

    /** Plain-text fire-and-forget. With mail disabled the email is only logged. */
    @Async
    public void send(String to, String subject, String body) { send(Sender.NOREPLY, to, subject, body); }

    /** Plain-text fire-and-forget from {@code sender}. With mail disabled the email is only logged. */
    @Async
    public void send(Sender sender, String to, String subject, String body) {
        JavaMailSender mailer = mailSender.getIfAvailable();
        if (!enabled || mailer == null) {
            log.info("[mail disabled] to={} subject='{}' body=\n{}", to, subject, body);
            return;
        }
        try {
            SimpleMailMessage msg = new SimpleMailMessage();
            msg.setFrom(fromFor(sender));
            msg.setTo(to);
            msg.setSubject(subject);
            msg.setText(body);
            mailer.send(msg);
            log.info("Email sent to={} subject='{}'", to, subject);
        } catch (Exception e) {
            log.warn("Could not send email to {}: {}", to, e.getMessage());
        }
    }

    /**
     * HTML email with a plain-text fallback. Both are included in the multipart message so every
     * mail client can render something. Fire-and-forget (@Async).
     */
    @Async
    public void sendHtml(String to, String subject, String htmlBody, String textBody) {
        sendHtml(Sender.NOREPLY, to, subject, htmlBody, textBody);
    }

    /** {@link #sendHtml(String, String, String, String)} from {@code sender}. */
    @Async
    public void sendHtml(Sender sender, String to, String subject, String htmlBody, String textBody) {
        JavaMailSender mailer = mailSender.getIfAvailable();
        if (!enabled || mailer == null) {
            log.info("[mail disabled] to={} subject='{}' (html)", to, subject);
            return;
        }
        try {
            MimeMessage msg = mailer.createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(msg, true, "UTF-8");
            helper.setFrom(fromFor(sender));
            helper.setTo(to);
            helper.setSubject(subject);
            if (textBody != null && !textBody.isBlank()) {
                helper.setText(textBody, htmlBody);
            } else {
                helper.setText(htmlBody, true);
            }
            if (htmlBody != null && htmlBody.contains("cid:medizonLogo") && LOGO_BYTES.length > 0) {
                helper.addInline("medizonLogo", new org.springframework.core.io.ByteArrayResource(LOGO_BYTES), "image/png");
            }
            mailer.send(msg);
            log.info("HTML email sent to={} subject='{}'", to, subject);
        } catch (MessagingException e) {
            log.warn("Could not send HTML email to {}: {}", to, e.getMessage());
        }
    }

    /**
     * HTML email with a file attached (an invoice PDF). Render the body and the file on the calling thread; this
     * only sends them. Fire-and-forget (@Async).
     */
    @Async
    public void sendHtmlWithAttachment(String to, String subject, String htmlBody, String textBody,
                                       String fileName, byte[] file, String contentType) {
        sendHtmlWithAttachment(Sender.NOREPLY, to, subject, htmlBody, textBody, fileName, file, contentType);
    }

    /** {@link #sendHtmlWithAttachment(String, String, String, String, String, byte[], String)} from {@code sender}. */
    @Async
    public void sendHtmlWithAttachment(Sender sender, String to, String subject, String htmlBody, String textBody,
                                       String fileName, byte[] file, String contentType) {
        JavaMailSender mailer = mailSender.getIfAvailable();
        if (!enabled || mailer == null) {
            log.info("[mail disabled] to={} subject='{}' attachment={} ({} bytes)", to, subject, fileName, file.length);
            return;
        }
        try {
            MimeMessage msg = mailer.createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(msg, true, "UTF-8");
            helper.setFrom(fromFor(sender));
            helper.setTo(to);
            helper.setSubject(subject);
            helper.setText(textBody == null || textBody.isBlank() ? subject : textBody, htmlBody);
            if (htmlBody != null && htmlBody.contains("cid:medizonLogo") && LOGO_BYTES.length > 0) {
                helper.addInline("medizonLogo", new org.springframework.core.io.ByteArrayResource(LOGO_BYTES), "image/png");
            }
            helper.addAttachment(fileName, new org.springframework.core.io.ByteArrayResource(file), contentType);
            mailer.send(msg);
            log.info("Email with attachment sent to={} subject='{}' file={}", to, subject, fileName);
        } catch (Exception e) {
            log.warn("Could not send email with attachment to {}: {}", to, e.getMessage());
        }
    }

    /** Renders a Thymeleaf HTML email template on the calling thread. */
    public String render(String templateName, Map<String, Object> variables) {
        Context context = new Context();
        if (variables != null) context.setVariables(variables);
        return templateEngine.process(templateName, context);
    }

    /**
     * Renders a Thymeleaf HTML email template and sends it asynchronously. Pass plain values only, never JPA
     * entities: they are read on the mail thread, after the caller's session is gone.
     */
    @Async
    public void sendTemplate(String to, String subject, String templateName, Map<String, Object> variables, String fallbackText) {
        sendTemplate(Sender.NOREPLY, to, subject, templateName, variables, fallbackText);
    }

    /** {@link #sendTemplate(String, String, String, Map, String)} from {@code sender}. */
    @Async
    public void sendTemplate(Sender sender, String to, String subject, String templateName, Map<String, Object> variables,
                             String fallbackText) {
        try {
            Context context = new Context();
            if (variables != null) {
                context.setVariables(variables);
            }
            String htmlContent = templateEngine.process(templateName, context);
            sendHtml(sender, to, subject, htmlContent, fallbackText != null ? fallbackText : subject);
        } catch (Exception e) {
            log.warn("Could not render/send template '{}' to {}: {}", templateName, to, e.getMessage());
            // Fallback to plain text if HTML rendering failed
            if (fallbackText != null && !fallbackText.isBlank()) {
                send(sender, to, subject, fallbackText);
            }
        }
    }
}
