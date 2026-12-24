package com.ofps.service;

import jakarta.mail.BodyPart;
import jakarta.mail.Multipart;
import jakarta.mail.Part;
import jakarta.mail.internet.MimeMessage;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.mail.javamail.MimeMessageHelper;

import static org.assertj.core.api.Assertions.assertThat;

/** The email logo is an inline image part the HTML points at with cid: (BUG-003 follow-up). */
class EmailBrandLogoTest {

    private MimeMessage build(String html) throws Exception {
        MimeMessage mime = new JavaMailSenderImpl().createMimeMessage();
        MimeMessageHelper helper = new MimeMessageHelper(mime, true, "UTF-8");
        helper.setTo("emp@oryfolks.com");
        helper.setText("plain", html);
        EmailService.addBrandLogo(helper, html);
        mime.saveChanges();
        return mime;
    }

    /** Depth-first: any part whose Content-ID is <brandLogo> and is an image. */
    private boolean hasInlineLogo(Part part) throws Exception {
        if (part.isMimeType("multipart/*")) {
            Multipart mp = (Multipart) part.getContent();
            for (int i = 0; i < mp.getCount(); i++) {
                if (hasInlineLogo(mp.getBodyPart(i))) return true;
            }
            return false;
        }
        String[] cid = part.getHeader("Content-ID");
        return cid != null && cid.length > 0 && cid[0].contains("brandLogo") && part.isMimeType("image/png");
    }

    @Test
    @DisplayName("HTML that references cid:brandLogo gets the logo attached as an inline PNG part")
    void attachesLogoWhenReferenced() throws Exception {
        MimeMessage m = build("<html><body><img src=\"cid:brandLogo\"/>Hi</body></html>");
        assertThat(hasInlineLogo(m)).isTrue();
    }

    @Test
    @DisplayName("HTML without the reference gets no logo part")
    void skipsWhenNotReferenced() throws Exception {
        MimeMessage m = build("<html><body>No logo here</body></html>");
        assertThat(hasInlineLogo(m)).isFalse();
    }
}
