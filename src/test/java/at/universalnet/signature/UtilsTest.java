package at.universalnet.signature;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Type;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import at.universalnet.signature.util.Utils;

/**
 * Unit tests for the pure helper logic (no container, no Spring context):
 * the mark pattern semantics used by MilterHandler and the generic type
 * resolution in Utils used by ReadOnlyRepositoryImpl.
 */
class UtilsTest {

	/** Default of config property template.mark.pattern. */
	private static final String MARK_PATTERN = "sig#(?<template>[^#]*)(#(?<mailAddress>[^#]*))?#sig";

	private static String group(String body, String groupName) {
		Matcher m = Pattern.compile(MARK_PATTERN).matcher(body);
		return m.find() ? m.group(groupName) : null;
	}

	@Nested
	@DisplayName("mark pattern (template.mark.pattern default)")
	class MarkPatternTest {

		@Test
		void plainMarkYieldsTemplateNameWithoutAddress() {
			assertEquals("template1", group("Hello sig#template1#sig world", "template"));
			assertNull(group("Hello sig#template1#sig world", "mailAddress"));
		}

		@Test
		void markWithAddressYieldsBothGroups() {
			String body = "x sig#template1#alias@example.com#sig y";
			assertEquals("template1", group(body, "template"));
			assertEquals("alias@example.com", group(body, "mailAddress"));
		}

		@Test
		void alternateAtCharacterStaysRawForThePattern() {
			// '%' variant: the pattern captures the raw value; the @-replacement
			// is MilterHandler logic (template.mark.alternate.at.char)
			String body = "x sig#template1#alias%example.com#sig y";
			assertEquals("template1", group(body, "template"));
			assertEquals("alias%example.com", group(body, "mailAddress"));
		}

		@Test
		void bodyWithoutMarkDoesNotMatch() {
			assertNull(group("Just a normal mail body.", "template"));
		}

		@Test
		void bareDoubleHashIsNoMark() {
			assertNull(group("##", "template"));
		}

		@Test
		void emptyTemplateNameIsCapturedAsEmptyGroup() {
			assertEquals("", group("a sig##sig b", "template"));
			assertNull(group("a sig##sig b", "mailAddress"));
		}

		@Test
		void onlyFirstMarkIsConsideredForTemplateChoice() {
			// MilterHandler replaces only the first match (matcher.find() once)
			assertEquals("first", group("sig#first#sig and sig#second#sig", "template"));
		}
	}

	@Nested
	@DisplayName("Utils.getClass type resolution (used by ReadOnlyRepositoryImpl)")
	class GetClassTest {

		@Test
		void resolvesPlainClass() {
			assertEquals(String.class, Utils.getClass(String.class));
		}

		@Test
		void resolvesParameterizedTypeToRawClass() throws Exception {
			Type type = holderField("names").getGenericType();
			assertEquals(List.class, Utils.getClass(type));
		}

		@Test
		void resolvesGenericArrayTypeToArrayClassOfRawComponent() throws Exception {
			// List<String>[] -> component raw type List -> List[].class
			Type type = holderField("matrix").getGenericType();
			Class<?> clazz = Utils.getClass(type);
			assertNotNull(clazz);
			assertTrue(clazz.isArray());
			assertEquals(List.class, clazz.getComponentType());
		}

		@Test
		void returnsNullForTypeVariable() {
			Type variable = GetTypeHolder.class.getTypeParameters()[0];
			assertNull(Utils.getClass(variable));
		}

		@Test
		void privateConstructorThrowsUnsupportedOperation() throws Exception {
			Constructor<Utils> constructor = Utils.class.getDeclaredConstructor();
			constructor.setAccessible(true);
			InvocationTargetException e = assertThrows(InvocationTargetException.class, constructor::newInstance);
			assertEquals(UnsupportedOperationException.class, e.getCause().getClass());
		}

		private Field holderField(String name) throws Exception {
			return GetTypeHolder.class.getDeclaredField(name);
		}
	}

	private static class GetTypeHolder<T> {
		@SuppressWarnings("unused")
		private List<String> names;
		@SuppressWarnings("unused")
		private List<String>[] matrix;
	}

}
