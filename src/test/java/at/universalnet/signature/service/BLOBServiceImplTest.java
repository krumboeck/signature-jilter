package at.universalnet.signature.service;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import org.apache.tika.config.TikaConfig;
import org.apache.tika.detect.Detector;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.mime.MediaType;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for BLOBServiceImpl with the injected Tika detector: real
 * detection (PNG, plain text) and the octet-stream fallback for a detector
 * that fails or cannot identify the input.
 */
class BLOBServiceImplTest {

	private static final byte[] PNG_MAGIC = { (byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A };

	@Test
	@DisplayName("real Tika detector recognizes a PNG blob")
	void detectsPng() {
		BLOBServiceImpl service = new BLOBServiceImpl(defaultDetector());
		assertEquals("image/png", service.detectMimeType(PNG_MAGIC));
	}

	@Test
	@DisplayName("real Tika detector recognizes plain text")
	void detectsPlainText() {
		BLOBServiceImpl service = new BLOBServiceImpl(defaultDetector());
		assertEquals("text/plain", service.detectMimeType("just text".getBytes(StandardCharsets.UTF_8)));
	}

	@Test
	@DisplayName("detector throwing IOException -> octet-stream fallback")
	void ioErrorFallsBackToOctetStream() {
		Detector failing = new Detector() {
			@Override
			public MediaType detect(InputStream stream, Metadata metadata) throws IOException {
				throw new IOException("boom");
			}
		};
		BLOBServiceImpl service = new BLOBServiceImpl(failing);
		assertEquals("application/octet-stream", service.detectMimeType(PNG_MAGIC));
	}

	@Test
	@DisplayName("detector returning application/octet-stream is passed through")
	void unknownTypeIsPassedThrough() {
		Detector unknown = new Detector() {
			@Override
			public MediaType detect(InputStream stream, Metadata metadata) {
				return MediaType.OCTET_STREAM;
			}
		};
		BLOBServiceImpl service = new BLOBServiceImpl(unknown);
		assertEquals("application/octet-stream", service.detectMimeType(PNG_MAGIC));
	}

	private static Detector defaultDetector() {
		try {
			return new TikaConfig().getDetector();
		} catch (Exception e) {
			throw new IllegalStateException(e);
		}
	}
}
