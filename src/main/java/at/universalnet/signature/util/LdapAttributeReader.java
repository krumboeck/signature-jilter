package at.universalnet.signature.util;

import java.lang.reflect.Field;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ldap.odm.annotations.Attribute;

/**
 * Reads an arbitrary LDAP attribute value from an ODM entry object
 * (ActiveDirectoryUser, LdapMailAccount) by resolving the configured
 * attribute name through the {@link Attribute} annotation — no per-entry
 * hardcoded fields, so administrators can configure any LDAP attribute
 * (e.g. extensionAttribute1, description, custom attributes).
 *
 * A missing attribute on the entry object is NOT an error: it simply counts
 * as "not set" (DEBUG log only) so that a mail never fails just because the
 * configured attribute is absent on a person.
 */
public final class LdapAttributeReader {

	private static final Logger LOG = LoggerFactory.getLogger(LdapAttributeReader.class);

	private LdapAttributeReader() {
		throw new UnsupportedOperationException();
	}

	/**
	 * Returns the String value of the configured LDAP attribute on the given
	 * entry object, or {@code null} if the attribute is not present, has no
	 * value or the value is not a String.
	 *
	 * @param entry
	 *            the person entry object (e.g. ActiveDirectoryUser,
	 *            LdapMailAccount) — may be null (returns null)
	 * @param attributeName
	 *            the configured LDAP attribute name (e.g.
	 *            "extensionAttribute1"); null or blank returns null
	 * @return the attribute value, or null when not set
	 */
	public static String getStringAttribute(Object entry, String attributeName) {
		if (entry == null || attributeName == null || attributeName.isBlank()) {
			return null;
		}
		Field field = findAttributeField(entry.getClass(), attributeName);
		if (field == null) {
			LOG.debug("LDAP attribute \"{}\" is not mapped on {}, treating it as not set",
					attributeName, entry.getClass().getSimpleName());
			return null;
		}
		field.setAccessible(true);
		try {
			Object value = field.get(entry);
			if (value == null) {
				return null;
			}
			if (value instanceof String stringValue) {
				return stringValue.isBlank() ? null : stringValue;
			}
			// Non-String attribute (byte[], List, Integer, ...): not usable as
			// a template name — counts as not set rather than failing.
			LOG.debug("LDAP attribute \"{}\" on {} is not a String value ({}), treating it as not set",
					attributeName, entry.getClass().getSimpleName(), value.getClass().getSimpleName());
			return null;
		} catch (ReflectiveOperationException e) {
			// Reflection problems must never break mail processing.
			LOG.debug("Cannot read LDAP attribute \"{}\" from {}: treating it as not set",
					attributeName, entry.getClass().getSimpleName(), e);
			return null;
		}
	}

	/**
	 * Returns the binary value of the configured LDAP attribute on the given
	 * entry object, or {@code null} if the attribute is not present, has no
	 * value or the value is not a byte array (e.g. the photo attributes
	 * thumbnailPhoto/jpegPhoto/photo for the signature photo CID mode).
	 *
	 * @param entry
	 *            the person entry object (e.g. ActiveDirectoryUser,
	 *            LdapMailAccount) — may be null (returns null)
	 * @param attributeName
	 *            the configured LDAP attribute name (e.g.
	 *            "thumbnailPhoto"); null or blank returns null
	 * @return the attribute value, or null when not set
	 */
	public static byte[] getBinaryAttribute(Object entry, String attributeName) {
		if (entry == null || attributeName == null || attributeName.isBlank()) {
			return null;
		}
		Field field = findAttributeField(entry.getClass(), attributeName);
		if (field == null) {
			LOG.debug("LDAP attribute \"{}\" is not mapped on {}, treating it as not set",
					attributeName, entry.getClass().getSimpleName());
			return null;
		}
		field.setAccessible(true);
		try {
			Object value = field.get(entry);
			if (value == null) {
				return null;
			}
			if (value instanceof byte[] binaryValue) {
				return binaryValue;
			}
			LOG.debug("LDAP attribute \"{}\" on {} is not a binary value ({}), treating it as not set",
					attributeName, entry.getClass().getSimpleName(), value.getClass().getSimpleName());
			return null;
		} catch (ReflectiveOperationException e) {
			LOG.debug("Cannot read LDAP attribute \"{}\" from {}: treating it as not set",
					attributeName, entry.getClass().getSimpleName(), e);
			return null;
		}
	}

	/**
	 * Finds the field of the entry class whose ODM {@link Attribute} name
	 * matches the configured attribute name (case-insensitive, LDAP
	 * attribute names are case-insensitive per RFC 4511).
	 */
	private static Field findAttributeField(Class<?> entryClass, String attributeName) {
		for (Class<?> current = entryClass; current != null && current != Object.class; current = current.getSuperclass()) {
			for (Field field : current.getDeclaredFields()) {
				Attribute annotation = field.getAnnotation(Attribute.class);
				if (annotation != null && attributeName.equalsIgnoreCase(annotation.name())) {
					return field;
				}
			}
		}
		return null;
	}
}
