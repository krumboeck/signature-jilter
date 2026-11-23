package at.universalnet.signature;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Map;
import java.util.Properties;

import jakarta.mail.MessagingException;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * MIME conversion of the raw milter body: parses the accumulated body bytes
 * (plus the collected headers as a synthetic message head) into a
 * MimeMessage and writes a processed message back to raw bytes.
 */
public class MimeRewriter {

	private static final Logger LOG = LoggerFactory.getLogger(MimeRewriter.class);

	/**
	 * Builds a MimeMessage from the collected headers and the raw body
	 * bytes. A synthetic Return-Path head keeps the parser happy when the
	 * milter body did not include any header line.
	 *
	 * @return the parsed message, or null if the body could not be parsed
	 */
	public MimeMessage readEmailBody(Map<String, String> messageHeaders, byte[] rawBody) {
		String fakeHeader = "Return-Path: <no-reply@example.invalid>\r\n";
		if (!messageHeaders.isEmpty()) {
			for (Map.Entry<String, String> header : messageHeaders.entrySet()) {
				fakeHeader += header.getKey() + ": " + header.getValue() + "\r\n";
			}
		}
		fakeHeader += "\r\n";

		byte[] head = fakeHeader.getBytes();
		byte[] body = new byte[head.length + rawBody.length];
		System.arraycopy(head, 0, body, 0, head.length);
		System.arraycopy(rawBody, 0, body, head.length, rawBody.length);

		try {
			Session s = Session.getInstance(new Properties());
			InputStream is = new ByteArrayInputStream(body);
			return new MimeMessage(s, is);
		} catch (MessagingException e) {
			LOG.error("Couldn't parse email body", e);
			return null;
		}
	}

	/**
	 * Serializes a processed message back to raw body bytes, or null if the
	 * content type is unknown or serialization fails.
	 */
	public byte[] writeEmailBody(MimeMessage message) {
		try (ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
			Object content = message.getContent();
			if (content instanceof String) {
				return ((String) content).getBytes();
			} else if (content instanceof jakarta.mail.Multipart) {
				jakarta.mail.Multipart multipart = (jakarta.mail.Multipart) content;
				multipart.writeTo(baos);
				baos.flush();
				return baos.toByteArray();
			} else {
				LOG.error("Unknown body type");
			}

		} catch (IOException | MessagingException e) {
			LOG.error("Generating the body failed with error", e);
		}
		return null;
	}
}
