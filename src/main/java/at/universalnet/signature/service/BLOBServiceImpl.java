package at.universalnet.signature.service;

import java.io.ByteArrayInputStream;
import java.io.IOException;

import org.apache.tika.detect.Detector;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.mime.MediaType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

@Service
public class BLOBServiceImpl implements BLOBService {

	private static final Logger LOG = LoggerFactory.getLogger(BLOBServiceImpl.class);
	private static final String UNKNOWN_MIMETYPE = "application/octet-stream";

	/** Tika default detector (composite, from the built-in media type rules). */
	private final Detector detector;

	public BLOBServiceImpl(Detector detector) {
		this.detector = detector;
	}

	@Override
	public String detectMimeType(byte[] data) {
		ByteArrayInputStream is = new ByteArrayInputStream(data);
		Metadata md = new Metadata();
		try {
			MediaType mediaType = detector.detect(is, md);
			return mediaType.getType() + "/" + mediaType.getSubtype();
		} catch (IOException e) {
			LOG.warn("Could not detect mime-type", e);
			return UNKNOWN_MIMETYPE;
		}
	}

}
