package at.universalnet.signature.service;

import java.security.SecureRandom;
import java.util.Base64;

import jakarta.mail.BodyPart;
import jakarta.mail.MessagingException;
import jakarta.mail.internet.MimeBodyPart;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import at.universalnet.signature.util.LdapAttributeReader;

/**
 * Prepares the signature photo for the CID embedding mode
 * (template.photo-mode=cid): generates the Content-ID value for one mark
 * (the core including the {@code @signature.jilter} domain, Issue #8)
 * and builds the MIME part carrying the photo bytes.
 *
 * Photo extraction works for the mapped binary photo attributes of the
 * person entry — the LDAP attribute name is resolved through the ODM
 * {@code @Attribute} annotation like everywhere else in this project
 * (see LdapAttributeReader): ActiveDirectoryUser carries thumbnailPhoto,
 * LdapMailAccount carries jpegPhoto and photo. The first attribute with
 * data wins (order thumbnailPhoto, jpegPhoto, photo).
 */
@Service
public class SignaturePhotoService {

	private static final Logger LOG = LoggerFactory.getLogger(SignaturePhotoService.class);

	/** Domain of generated Content-IDs. */
	static final String CID_DOMAIN = "signature.jilter";

	/** Content-ID core prefix: "signature-photo.<random>". */
	static final String CID_PREFIX = "signature-photo.";

	private static final String HEADER_CONTENT_ID = "Content-ID";

	private static final String HEADER_CONTENT_DISPOSITION = "Content-Disposition";

	/** Photo attributes checked in order for the CID mode. */
	private static final String[] PHOTO_ATTRIBUTES = { "thumbnailPhoto", "jpegPhoto", "photo" };

	private final BLOBService blobService;

	private final SecureRandom secureRandom = new SecureRandom();

	public SignaturePhotoService(BLOBService blobService) {
		this.blobService = blobService;
	}

	/**
	 * Generates the photoCid placeholder value for one mark: a random
	 * Content-ID value the template references as
	 * {@code src="cid:${photoCid}"}. The value includes the
	 * {@code @signature.jilter} domain but NOT the angle brackets
	 * (Issue #8): {@link #contentIdFor(String)} only wraps it in
	 * {@code <>}, so the html reference and the MIME part header are
	 * built from the same value and cannot diverge (RFC 2392 exact
	 * match).
	 */
	public String generatePhotoCid() {
		byte[] randomness = new byte[16];
		secureRandom.nextBytes(randomness);
		return CID_PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(randomness)
				+ "@" + CID_DOMAIN;
	}

	/**
	 * Full Content-ID header value for a photoCid placeholder:
	 * {@code <photoCid>} — the placeholder already carries the
	 * {@code @signature.jilter} domain, so this only wraps it in the
	 * angle brackets.
	 */
	public String contentIdFor(String photoCid) {
		return "<" + photoCid + ">";
	}

	/**
	 * Builds the MIME part for the CID mode: the photo bytes with the
	 * detected content type (Tika, fallback image/jpeg), a Content-ID
	 * header matching the {@code src="cid:${photoCid}"} template
	 * reference and {@code Content-Disposition: inline}.
	 *
	 * @param photo
	 *            the photo bytes (e.g. the thumbnailPhoto of the person)
	 * @param photoCid
	 *            the photoCid placeholder value of the mark
	 * @return the inline photo part for the multipart
	 * @throws MessagingException
	 *             when the part cannot be built
	 */
	public BodyPart buildPhotoPart(byte[] photo, String photoCid) throws MessagingException {
		if (photo == null || photo.length == 0) {
			throw new IllegalArgumentException("photo bytes required for the CID part");
		}
		if (photoCid == null || photoCid.isBlank()) {
			throw new IllegalArgumentException("photoCid required for the CID part");
		}
		String mimeType = blobService.detectMimeType(photo);
		if (mimeType == null || mimeType.isBlank()) {
			mimeType = "image/jpeg";
		}
		MimeBodyPart photoPart = new MimeBodyPart();
		photoPart.setContent(photo, mimeType);
		photoPart.setHeader(HEADER_CONTENT_ID, contentIdFor(photoCid));
		photoPart.setHeader(HEADER_CONTENT_DISPOSITION, "inline");
		LOG.debug("Photo CID part built: {} bytes, type {}, Content-ID {}", photo.length, mimeType,
				contentIdFor(photoCid));
		return photoPart;
	}

	/**
	 * Shared inline MIME part builder (photo CID mode and template
	 * directory files, Issue #6): the bytes with the Tika-detected content
	 * type, a Content-Disposition: inline and the given Content-ID header.
	 *
	 * <p>MIME detection runs Tika on the bytes first (production default
	 * detector, see BLOBServiceImpl); when Tika keeps silent
	 * ({@code application/octet-stream}) the extension of the optional
	 * file name hint decides, else the given fallback type.
	 *
	 * @param bytes
	 *            the payload (required, non-empty)
	 * @param contentIdHeader
	 *            the full Content-ID header value, e.g.
	 *            {@code <template-image.logo.png.<rand>@signature.jilter>}
	 *            (required, non-blank)
	 * @param mimeTypeHint
	 *            file name whose extension backs the Tika fallback (may
	 *            be null — falls back to the given fallback type)
	 * @param fallbackMimeType
	 *            type when neither Tika nor the extension hint matches
	 *            (required; photo mode: image/jpeg)
	 * @return the inline part for the multipart
	 * @throws MessagingException
	 *             when the part cannot be built
	 */
	public BodyPart buildInlinePart(byte[] bytes, String contentIdHeader, String mimeTypeHint,
			String fallbackMimeType) throws MessagingException {
		if (bytes == null || bytes.length == 0) {
			throw new IllegalArgumentException("bytes required for the inline part");
		}
		if (contentIdHeader == null || contentIdHeader.isBlank()) {
			throw new IllegalArgumentException("contentIdHeader required for the inline part");
		}
		String mimeType = blobService.detectMimeType(bytes);
		if (mimeType == null || mimeType.isBlank() || "application/octet-stream".equals(mimeType)) {
			mimeType = extensionFallback(mimeTypeHint, fallbackMimeType);
			LOG.debug("Tika silent on inline part {} — using fallback type {}", contentIdHeader, mimeType);
		}
		MimeBodyPart part = new MimeBodyPart();
		part.setContent(bytes, mimeType);
		part.setHeader(HEADER_CONTENT_ID, contentIdHeader);
		part.setHeader(HEADER_CONTENT_DISPOSITION, "inline");
		LOG.debug("Inline part built: {} bytes, type {}, Content-ID {}", bytes.length, mimeType, contentIdHeader);
		return part;
	}

	/** Extension-based MIME fallback for silent Tika results. */
	private static String extensionFallback(String fileNameHint, String fallbackMimeType) {
		if (fileNameHint != null) {
			int dot = fileNameHint.lastIndexOf('.');
			if (dot >= 0 && dot < fileNameHint.length() - 1) {
				switch (fileNameHint.substring(dot + 1).toLowerCase(java.util.Locale.ROOT)) {
					case "png":
						return "image/png";
					case "jpg":
					case "jpeg":
						return "image/jpeg";
					case "gif":
						return "image/gif";
					case "webp":
						return "image/webp";
					case "svg":
						return "image/svg+xml";
					default:
						break;
				}
			}
		}
		return fallbackMimeType;
	}

	/**
	 * Extracts the photo bytes of a person entry for the CID mode: the
	 * first mapped photo attribute that carries data.
	 *
	 * @param personAttributes
	 *            the person entry object (ActiveDirectoryUser,
	 *            LdapMailAccount) — may be null (returns null)
	 * @return the photo bytes, or null when the entry has no photo
	 */
	public byte[] extractPhoto(Object personAttributes) {
		if (personAttributes == null) {
			return null;
		}
		for (String attributeName : PHOTO_ATTRIBUTES) {
			byte[] photo = LdapAttributeReader.getBinaryAttribute(personAttributes, attributeName);
			if (photo != null && photo.length > 0) {
				return photo;
			}
		}
		LOG.debug("No photo attribute with data on {}", personAttributes.getClass().getSimpleName());
		return null;
	}

}
