package com.orthoflow.auth.infrastructure.adapter.notification;

import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mail.javamail.JavaMailSender;

import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class MailPasswordResetNotifierTest {

    @Test
    @SuppressWarnings("unchecked")
    void theEmailNamesTheProductAndCarriesTheLink() throws Exception {
        MimeMessage mime = new MimeMessage(Session.getInstance(new Properties()));
        JavaMailSender sender = mock(JavaMailSender.class);
        when(sender.createMimeMessage()).thenReturn(mime);
        ObjectProvider<JavaMailSender> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(sender);

        new MailPasswordResetNotifier(provider, true, "no-reply@example.com", false)
                .sendResetLink("someone@example.com", "https://example.com/reset?token=t");

        verify(sender).send(mime);
        assertThat(mime.getSubject()).startsWith("Vocaldent : ");
        assertThat(mime.getContent().toString())
                .contains("votre compte Vocaldent", "your Vocaldent account", "https://example.com/reset?token=t")
                .doesNotContain("OrthoFlow");
    }
}
