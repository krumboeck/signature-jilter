package at.universalnet.signature.config;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Unit tests for the multidomain template path resolution: flat legacy mode,
 * per-domain mode, alias mapping and the fallback order.
 */
class TemplatePathResolverTest {

	@TempDir
	Path templateDir;

	private TemplatePathResolver resolver;

	@BeforeEach
	void setUp() {
		resolver = new TemplatePathResolver(templateDir.toString(), "");
	}

	@Test
	@DisplayName("flat mode: no domain subdirectories -> plain template path (legacy behaviour)")
	void flatModeResolvesPlainPath() {
		// no subdirectories created -> flat mode
		assertEquals(java.util.List.of("default.txt"),
				resolver.resolveTemplatePaths("example.com", "default.txt"));
	}

	@Test
	@DisplayName("flat mode: null domain (no From address) -> plain path")
	void nullDomainResolvesPlainPath() {
		assertEquals(java.util.List.of("default.txt"), resolver.resolveTemplatePaths(null, "default.txt"));
	}

	@Test
	@DisplayName("domain mode: domain directory first, flat root as fallback")
	void domainModeResolvesDomainFirstThenRoot() throws IOException {
		Files.createDirectories(templateDir.resolve("example.com"));

		assertEquals(java.util.List.of("example.com/default.txt", "default.txt"),
				resolver.resolveTemplatePaths("example.com", "default.txt"));
	}

	@Test
	@DisplayName("domain mode: domain WITHOUT directory keeps flat behaviour")
	void domainWithoutDirectoryResolvesFlat() throws IOException {
		Files.createDirectories(templateDir.resolve("example.com"));

		assertEquals(java.util.List.of("default.txt"),
				resolver.resolveTemplatePaths("other.example", "default.txt"));
	}

	@Test
	@DisplayName("alias mapping: alias domain resolves to the main domain directory")
	void aliasResolvesToMainDomainDirectory() throws IOException {
		resolver = new TemplatePathResolver(templateDir.toString(), "mail.example.com=example.com,second.example=example.com");
		Files.createDirectories(templateDir.resolve("example.com"));

		assertEquals(java.util.List.of("example.com/default.txt", "default.txt"),
				resolver.resolveTemplatePaths("mail.example.com", "default.txt"));
	}

	@Test
	@DisplayName("alias mapping: malformed pairs are ignored, valid ones still work")
	void malformedAliasesAreIgnored() throws IOException {
		resolver = new TemplatePathResolver(templateDir.toString(), "novalue,=nomain,mail.example.com=example.com,");
		Files.createDirectories(templateDir.resolve("example.com"));

		assertEquals(java.util.List.of("example.com/default.txt", "default.txt"),
				resolver.resolveTemplatePaths("mail.example.com", "default.txt"));
	}

	@Test
	@DisplayName("alias for a domain WITHOUT directory: flat behaviour")
	void aliasWithoutTargetDirectoryResolvesFlat() {
		resolver = new TemplatePathResolver(templateDir.toString(), "mail.example.com=example.com");
		// no directories at all -> flat mode entirely
		assertEquals(java.util.List.of("default.txt"),
				resolver.resolveTemplatePaths("mail.example.com", "default.txt"));
	}

	@Test
	@DisplayName("alias mapping: alias target directory exists -> domain path, flat fallback")
	void aliasWithTargetDirectoryResolvesDomainPath() throws IOException {
		resolver = new TemplatePathResolver(templateDir.toString(), "mail.example.com=example.com");
		Files.createDirectories(templateDir.resolve("example.com"));

		assertEquals(java.util.List.of("example.com/default.txt", "default.txt"),
				resolver.resolveTemplatePaths("mail.example.com", "default.txt"));
	}
}
