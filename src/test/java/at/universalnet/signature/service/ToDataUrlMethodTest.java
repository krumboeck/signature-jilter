package at.universalnet.signature.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Collections;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import freemarker.template.TemplateModel;
import freemarker.template.TemplateModelException;

/**
 * Unit tests for ToDataUrlMethod (BLOB -> data-URL for template usage).
 * The BLOBService dependency is stubbed manually — no Spring context needed.
 */
class ToDataUrlMethodTest {

	private static final byte[] PNG_MAGIC = { (byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A };

	private ToDataUrlMethod method;

	@BeforeEach
	void setUp() {
		method = new ToDataUrlMethod();
		// field injection via jakarta.inject @Inject: set the field directly
		inject(method, "blobService", (BLOBService) data -> {
			if (data != null && data.length >= 4 && data[0] == PNG_MAGIC[0] && data[1] == 'P') {
				return "image/png";
			}
			return "application/octet-stream";
		});
	}

	private static void inject(Object target, String fieldName, Object value) {
		try {
			java.lang.reflect.Field field = target.getClass().getDeclaredField(fieldName);
			field.setAccessible(true);
			field.set(target, value);
		} catch (ReflectiveOperationException e) {
			throw new IllegalStateException("Cannot inject field " + fieldName, e);
		}
	}

	@Test
	@DisplayName("valid blob with filename -> data:<mime>;filename=<name>;base64,<b64>")
	void validBlobWithFilename() throws TemplateModelException {
		Object result = method.exec(List.of(PNG_MAGIC, "logo.png"));
		assertEquals("data:image/png;filename=logo.png;base64," + java.util.Base64.getEncoder().encodeToString(PNG_MAGIC),
				result);
	}

	@Test
	@DisplayName("valid blob without filename -> default filename binary.dat")
	void validBlobWithoutFilename() throws TemplateModelException {
		Object result = method.exec(List.of(PNG_MAGIC));
		String expected = "data:image/png;filename=binary.dat;base64,"
				+ java.util.Base64.getEncoder().encodeToString(PNG_MAGIC);
		assertEquals(expected, result);
	}

	@Test
	@DisplayName("second argument must be a String")
	void secondArgumentMustBeString() {
		TemplateModelException e = assertThrows(TemplateModelException.class,
				() -> method.exec(List.of(PNG_MAGIC, 42)));
		assertEquals("Second argument has to be a String", e.getMessage());
	}

	@Test
	@DisplayName("first argument must be a byte array")
	void firstArgumentMustBeByteArray() {
		TemplateModelException e = assertThrows(TemplateModelException.class, () -> method.exec(List.of("no bytes")));
		assertTrue(e.getMessage().startsWith("First argument has to be a byte array"), "message: " + e.getMessage());
	}

	@Test
	@DisplayName("no argument -> TemplateModelException 'Only one or two arguments'")
	void noArgumentThrows() {
		TemplateModelException e = assertThrows(TemplateModelException.class, () -> method.exec(Collections.emptyList()));
		assertEquals("Only one or two arguments", e.getMessage());
	}

	@Test
	@DisplayName("three arguments -> TemplateModelException 'Only one or two arguments'")
	void threeArgumentsThrow() throws TemplateModelException {
		TemplateModelException e = assertThrows(TemplateModelException.class,
				() -> method.exec(List.of(PNG_MAGIC, "a.png", "extra")));
		assertEquals("Only one or two arguments", e.getMessage());
	}

	// --- Issue #5: wrapped arguments (what FreeMarker really passes) ----------

	/**
	 * Wraps an object exactly like FreeMarker does during template
	 * processing: through a BeansWrapper the data model uses.
	 */
	private static TemplateModel wrap(Object value) throws TemplateModelException {
		return new freemarker.ext.beans.BeansWrapperBuilder(freemarker.template.Configuration.VERSION_2_3_34)
				.build().wrap(value);
	}

	@Test
	@DisplayName("wrapped byte[] (ByteArrayModel, the template call shape) -> data-URL like the raw call")
	void wrappedByteArrayWorks() throws TemplateModelException {
		Object result = method.exec(List.of(wrap(PNG_MAGIC), wrap("logo.png")));
		assertEquals("data:image/png;filename=logo.png;base64," + java.util.Base64.getEncoder().encodeToString(PNG_MAGIC),
			result);
	}

	@Test
	@DisplayName("wrapped byte[] without filename -> default filename binary.dat")
	void wrappedByteArrayWithoutFilenameWorks() throws TemplateModelException {
		Object result = method.exec(List.of(wrap(PNG_MAGIC)));
		String expected = "data:image/png;filename=binary.dat;base64,"
			+ java.util.Base64.getEncoder().encodeToString(PNG_MAGIC);
		assertEquals(expected, result);
	}

	@Test
	@DisplayName("wrapped null (missing attribute) -> 'First argument has to be a byte array'")
	void wrappedNullFailsWithByteArrayError() throws TemplateModelException {
		TemplateModelException e = assertThrows(TemplateModelException.class,
				() -> method.exec(java.util.Arrays.asList((Object) wrap(null))));
		assertTrue(e.getMessage().startsWith("First argument has to be a byte array"), "message: " + e.getMessage());
	}

	@Test
	@DisplayName("wrapped non-byte[] (String) -> 'First argument has to be a byte array'")
	void wrappedStringFailsWithByteArrayError() throws TemplateModelException {
		TemplateModelException e = assertThrows(TemplateModelException.class,
				() -> method.exec(List.of(wrap("no bytes"))));
		assertTrue(e.getMessage().startsWith("First argument has to be a byte array"), "message: " + e.getMessage());
	}

	// --- real template proof: the production call shape a 1.2 FTL makes -----

	@Test
	@DisplayName("real FreeMarker template ${toDataUrl(ldap.thumbnailPhoto)} renders the data-URL (1.2 regression)")
	void realTemplateToDataUrlCallRenders() throws Exception {
		// data model exactly like TemplateApplier.processTemplate provides:
		// a raw Map with the person bean — the template engine wraps the
		// byte[] getter value itself (a named class, like the production
		// ActiveDirectoryUser; anonymous classes confuse the bean lookup).
		java.util.Map<String, Object> root = new java.util.HashMap<>();
		root.put("ldap", new TestPerson());
		root.put("toDataUrl", method);

		freemarker.template.Configuration cfg = new freemarker.template.Configuration(
				freemarker.template.Configuration.VERSION_2_3_34);
		freemarker.template.Template template = new freemarker.template.Template("inline",
				new java.io.StringReader("${toDataUrl(ldap.thumbnailPhoto)}"), cfg);

		java.io.StringWriter out = new java.io.StringWriter();
		template.process(root, out);

		assertTrue(out.toString().startsWith("data:image/png;filename=binary.dat;base64,"),
			"the production template call shape must render a data-URL, got: " + out);
	}

	/** Person bean with a raw byte[] photo getter, like ActiveDirectoryUser. */
	public static class TestPerson {
		public byte[] getThumbnailPhoto() {
			return PNG_MAGIC;
		}
	}
}
