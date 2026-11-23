package at.universalnet.signature.service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import jakarta.mail.BodyPart;
import jakarta.mail.MessagingException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import at.universalnet.signature.config.TemplatePathResolver;

import freemarker.template.TemplateMethodModelEx;
import freemarker.template.TemplateModel;
import freemarker.template.TemplateModelException;
import freemarker.template.utility.DeepUnwrap;

/**
 * FreeMarker method {@code cid('logo.png')} for templates: embeds a file
 * from the template directory as its own MIME part with a generated
 * Content-ID and returns the CID value — the full Content-ID including
 * the {@code @signature.jilter} domain, without angle brackets — for
 * {@code src="cid:..."} references, so the html reference and the part
 * header cannot diverge (RFC 2392 exact match, Issue #8). It is the
 * directory-asset counterpart of {@link ToDataUrlMethod} (which inlines
 * the LDAP photo bytes as a data: URL) and of the photo CID mode (which
 * embeds the LDAP photo as MIME part).
 *
 * <p>One instance lives per mail: the TemplateApplier creates it in its
 * constructor and hands the same instance to every mark render of the
 * message, so the per-message CID cache deduplicates across all parts
 * (the same file is embedded as ONE part per mail) and the created parts
 * land in the applier's pending-parts list, which the applier attaches to
 * the message multipart after the template run (same pattern as the
 * photo CID mode, see SignaturePhotoService/TemplateApplier).
 *
 * <p>Behavioural contract (Issue #6):
 * <ul>
 * <li><b>Path safety:</b> only regular files inside the template root
 * resolve. Absolute paths are rejected, and {@code ..} segments that
 * would escape the root abort the lookup. The candidate order follows
 * the multidomain template resolution (domain subdirectory first, flat
 * root second) — the image sits next to the template that uses it.</li>
 * <li><b>Missing or unreadable file:</b> returns an empty string and
 * logs WARN — the mail is NEVER failed. Templates can hide the
 * reference with {@code <#if cid('logo.png')?has_content>}.</li>
 * <li><b>MIME type:</b> detected by Tika on the file bytes (like the
 * photo CID mode); when detection stays silent the file extension
 * decides, else {@code application/octet-stream}.</li>
 * <li><b>Content-ID:</b> {@code <template-image.<name>.<rand>@signature.jilter>}
 * — same domain as the photo part, with the file name in the core. The
 * domain is part of the returned CID value (Issue #8): the interpolated
 * {@code cid:} reference carries the same full Content-ID as the part
 * header, which is what RFC 2392 requires for exact matching.</li>
 * <li><b>Deduplication:</b> per mail, keyed by the canonical resolved
 * path — however the template spells the name, the same file yields the
 * same CID value and exactly one MIME part.</li>
 * </ul>
 *
 * <p>No new configuration property: the method is always available in
 * the data model under {@code cid}; templates opt in by calling it.
 */
public class TemplateCidMethod implements TemplateMethodModelEx {

	private static final Logger LOG = LoggerFactory.getLogger(TemplateCidMethod.class);

	/**
	 * Content-ID value prefix: "template-image." (the
	 * {@code @signature.jilter} domain is part of the value and appended
	 * by {@link #buildCidCore(String)}).
	 */
	static final String CID_PREFIX = "template-image.";

	private static final String HEADER_CONTENT_DISPOSITION = "Content-Disposition";

	/** MIME type when neither Tika nor an extension hint matches. */
	private static final String FALLBACK_MIME_TYPE = "application/octet-stream";

	private final SignaturePhotoService signaturePhotoService;

	private final String templateRootDir;

	private final TemplatePathResolver templatePathResolver;

	/** Sender domain of the current mail, read lazily at render time. */
	private final Supplier<String> senderDomain;

	/** Sink for built parts — the applier's pending-parts list. */
	private final List<BodyPart> pendingPartsSink;

	/** CID cache of the current mail: canonical path -> CID value. */
	private final Map<String, String> cidCache = new HashMap<>();

	private final SecureRandom secureRandom = new SecureRandom();

	/**
	 * @param signaturePhotoService
	 *            provides the Tika MIME detection and part building
	 * @param templateRootDir
	 *            the flat {@code template.dir} root (never null)
	 * @param templatePathResolver
	 *            multidomain path resolution (domain dir first, root fallback)
	 * @param senderDomain
	 *            supplier of the sender domain of the current mail
	 * @param pendingPartsSink
	 *            list the built parts are added to for the post-run attach
	 */
	public TemplateCidMethod(SignaturePhotoService signaturePhotoService,
			String templateRootDir,
			TemplatePathResolver templatePathResolver,
			Supplier<String> senderDomain,
			List<BodyPart> pendingPartsSink) {
		this.signaturePhotoService = signaturePhotoService;
		this.templateRootDir = templateRootDir;
		this.templatePathResolver = templatePathResolver;
		this.senderDomain = senderDomain;
		this.pendingPartsSink = pendingPartsSink;
	}

	@Override
	public Object exec(List arguments) throws TemplateModelException {
		if (arguments.size() != 1) {
			throw new TemplateModelException("Exactly one argument (file name) expected, got " + arguments.size());
		}
		String fileName = unwrapString(arguments.get(0));
		if (fileName == null || fileName.isBlank()) {
			LOG.warn("cid() called without a usable file name — returning empty string");
			return "";
		}
		return cid(fileName);
	}

	/**
	 * Resolves a template-relative file, registers its MIME part and
	 * returns the CID value for {@code src="cid:<value>"} references —
	 * the full Content-ID including the {@code @signature.jilter}
	 * domain, without angle brackets (Issue #8).
	 *
	 * @param fileName
	 *            file name relative to the template root, e.g.
	 *            {@code logo.png} — a domain subdirectory prefix follows the
	 *            normal multidomain candidate order
	 * @return the full CID value, or an empty string when the file is
	 *         missing, unreadable or unsafe (WARN log — the mail is never
	 *         failed)
	 */
	public String cid(String fileName) {
		String cleaned = fileName == null ? "" : fileName.trim();
		if (cleaned.isEmpty()) {
			LOG.warn("cid() called without a usable file name — returning empty string");
			return "";
		}
		Path file = locate(cleaned);
		if (file == null) {
			return "";
		}
		String cacheKey = file.toString();
		String cachedValue = cidCache.get(cacheKey);
		if (cachedValue != null) {
			LOG.debug("Template CID for {} already embedded in this mail — reusing CID value", cleaned);
			return cachedValue;
		}
		byte[] bytes;
		try {
			bytes = Files.readAllBytes(file);
		} catch (IOException e) {
			LOG.warn("Template file \"{}\" cannot be read ({}): {} — cid returns empty string, mail continues",
					cleaned, file, e.getMessage());
			return "";
		}
		if (bytes.length == 0) {
			LOG.warn("Template file \"{}\" is empty — cid returns empty string, mail continues", cleaned);
			return "";
		}
		String cidValue = buildCidCore(cleaned);
		try {
			BodyPart part = signaturePhotoService.buildInlinePart(bytes,
					contentIdHeaderFor(cidValue), cleaned, FALLBACK_MIME_TYPE);
			pendingPartsSink.add(part);
		} catch (MessagingException e) {
			LOG.warn("Could not build the MIME part for template file \"{}\" — cid returns empty string, mail continues",
					cleaned, e);
			return "";
		}
		cidCache.put(cacheKey, cidValue);
		LOG.debug("Template CID for \"{}\": value {}, file {}", cleaned, cidValue, file);
		return cidValue;
	}

	// --- path safety --------------------------------------------------------

	/**
	 * Resolves the file name to an existing regular file INSIDE the
	 * template root, trying the multidomain candidates in order (domain
	 * directory first, flat root second — the same order the template
	 * itself is loaded with).
	 *
	 * @return the resolved file, or null when nothing safe exists (WARN)
	 */
	private Path locate(String fileName) {
		if (Paths.get(fileName).isAbsolute()) {
			LOG.warn("cid(\"{}\") rejected: absolute paths are not allowed — only files inside the template root",
					fileName);
			return null;
		}
		Path root = Paths.get(templateRootDir).toAbsolutePath().normalize();
		for (String candidate : templatePathResolver.resolveTemplatePaths(senderDomain.get(), fileName)) {
			Path file = root.resolve(candidate).normalize();
			if (!file.startsWith(root)) {
				LOG.warn("cid(\"{}\") rejected: path escapes the template root", fileName);
				return null;
			}
			if (Files.isRegularFile(file)) {
				return file;
			}
			LOG.debug("cid(\"{}\"): candidate {} not found, trying fallback", fileName, file);
		}
		LOG.warn("cid(\"{}\"): file not found inside the template root \"{}\" — returning empty string, mail continues",
				fileName, templateRootDir);
		return null;
	}

	// --- CID value and part helpers -------------------------------------------

	/**
	 * CID value for a file name: {@code template-image.<sanitised
	 * name>.<randbase>@signature.jilter} — readable in logs, unique per
	 * file per mail. The domain is part of the value (Issue #8): the html
	 * {@code cid:} reference and the part's Content-ID header are both
	 * built from the SAME value and cannot diverge.
	 */
	public String buildCidCore(String fileName) {
		return CID_PREFIX + sanitiseName(fileName) + "." + randomBase()
				+ "@" + SignaturePhotoService.CID_DOMAIN;
	}

	/**
	 * Full Content-ID header value: {@code <cidValue>} — the value
	 * already carries the {@code @signature.jilter} domain (Issue #8),
	 * so this only wraps it in the angle brackets.
	 */
	static String contentIdHeaderFor(String cidValue) {
		return "<" + cidValue + ">";
	}

	/** File name part only, reduced to CID-safe characters. */
	private static String sanitiseName(String fileName) {
		String name = fileName;
		int slash = name.lastIndexOf('/');
		if (slash >= 0) {
			name = name.substring(slash + 1);
		}
		StringBuilder sb = new StringBuilder();
		for (int i = 0; i < name.length(); i++) {
			char c = name.charAt(i);
			// Dots stay: the Content-ID keeps the readable file extension
			// (template-image.logo.png.<rand>), like the photo CID prefix.
			if (Character.isLetterOrDigit(c) || c == '-' || c == '_' || c == '.') {
				sb.append(c);
			} else {
				sb.append('_');
			}
		}
		String result = sb.toString();
		return result.isEmpty() ? "file" : result;
	}

	private String randomBase() {
		byte[] randomness = new byte[16];
		secureRandom.nextBytes(randomness);
		return Base64.getUrlEncoder().withoutPadding().encodeToString(randomness);
	}

	/**
	 * Unwraps a FreeMarker argument into a raw String — the same shape
	 * handling as ToDataUrlMethod: plain strings pass through, wrapped
	 * models (StringModel) are unwrapped permissively.
	 */
	private static String unwrapString(Object argument) throws TemplateModelException {
		if (argument == null) {
			return null;
		}
		if (argument instanceof String string) {
			return string;
		}
		if (argument instanceof TemplateModel) {
			Object unwrapped = DeepUnwrap.permissiveUnwrap((TemplateModel) argument);
			return unwrapped instanceof String string ? string : null;
		}
		return null;
	}

}
