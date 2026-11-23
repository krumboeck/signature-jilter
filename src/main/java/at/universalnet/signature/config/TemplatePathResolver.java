package at.universalnet.signature.config;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Resolves the FreeMarker template path for a message, supporting optional
 * per-domain template directories (multidomain mode).
 *
 * Mode detection (per lookup, stateless): if the sender domain has a
 * subdirectory of the same name below template.dir, multidomain mode is
 * active for that domain — templates load from that subdirectory first,
 * with the flat template.dir root as fallback. Domains without a
 * subdirectory keep the flat legacy behaviour, as do deployments without
 * any subdirectory: existing configurations continue to work unchanged.
 *
 * Alias mapping (optional): template.domain.aliases holds comma-separated
 * {@code alias=maindomain} pairs; mails from an alias domain use the
 * template directory of the main domain. Empty or missing = no mapping.
 *
 * A template missing in both the domain directory and the flat root makes
 * MilterHandler raise TemplateException as before (mails without a mark
 * are unaffected — MarkNotFoundException path).
 *
 * The lookup domain is the domain of the message sender (From address),
 * not the optional alias address inside the template mark.
 */
@Component
public class TemplatePathResolver {

	private static final Logger LOG = LoggerFactory.getLogger(TemplatePathResolver.class);

	private final String templateDir;
	private final String domainAliases;

	public TemplatePathResolver(
			@Value("${template.dir}") String templateDir,
			@Value("${template.domain.aliases:}") String domainAliases) {
		this.templateDir = templateDir;
		this.domainAliases = domainAliases;
	}

	/**
	 * Returns the FreeMarker template path candidates for the given sender
	 * domain in lookup order: domain directory first (alias-mapped if
	 * configured), flat root as fallback — or the plain flat path in legacy
	 * mode.
	 *
	 * @param domain
	 *            the sender domain of the current message (may be null —
	 *            resolves to the flat path)
	 * @param fileName
	 *            the template file name, e.g. "default.txt"
	 * @return ordered list of template paths to try
	 */
	public List<String> resolveTemplatePaths(String domain, String fileName) {
		if (domain == null) {
			return List.of(fileName);
		}
		String effectiveDomain = effectiveDomain(domain);
		if (hasDomainDirectory(effectiveDomain)) {
			return List.of(effectiveDomain + "/" + fileName, fileName);
		}
		// Flat legacy mode: unchanged behaviour for existing deployments
		return List.of(fileName);
	}

	/**
	 * Effective sender domain for configuration keys (Issue #9): the
	 * alias-mapped main domain ({@code template.domain.aliases}) for the
	 * given sender domain, or the domain itself — the same effective
	 * domain {@link #resolveTemplatePaths(String, String)} bases its
	 * domain directory candidates on. The short mark's per-domain
	 * template override
	 * ({@code template.mark.default-template-overrides.<domain>}) is
	 * keyed by this domain, so alias senders resolve to the main
	 * domain's configured template.
	 *
	 * @return the effective domain, or null when the domain is null/blank
	 */
	public String effectiveSenderDomain(String domain) {
		if (domain == null || domain.isBlank()) {
			return null;
		}
		return effectiveDomain(domain);
	}

	private String effectiveDomain(String domain) {
		Map<String, String> aliases = parseAliases(domainAliases);
		return aliases.getOrDefault(domain, domain);
	}

	private boolean hasDomainDirectory(String domain) {
		if (templateDir == null || domain == null || domain.isEmpty()) {
			return false;
		}
		return Files.isDirectory(Paths.get(templateDir).resolve(domain));
	}

	private static Map<String, String> parseAliases(String aliases) {
		Map<String, String> mapping = new HashMap<>();
		if (aliases == null || aliases.isBlank()) {
			return mapping;
		}
		for (String pair : aliases.split(",")) {
			String trimmed = pair.trim();
			if (trimmed.isEmpty()) {
				continue;
			}
			int separator = trimmed.indexOf('=');
			if (separator <= 0 || separator == trimmed.length() - 1) {
				LOG.warn("Ignoring malformed template domain alias (expected 'alias=maindomain'): " + trimmed);
				continue;
			}
			mapping.put(trimmed.substring(0, separator).trim(), trimmed.substring(separator + 1).trim());
		}
		return mapping;
	}
}
