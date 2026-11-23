package at.universalnet.signature.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import at.universalnet.ldap.api.main.entry.ActiveDirectoryUser;
import at.universalnet.ldap.api.main.entry.LdapMailAccount;

/**
 * Unit tests for the dynamic LDAP attribute reading via the ODM
 * @Attribute annotation: string values, unmapped attributes, non-string
 * values, null entries and case-insensitive attribute names. Fictitious
 * data only.
 */
class LdapAttributeReaderTest {

	@Test
	@DisplayName("ad entry: string attribute is read via @Attribute name")
	void readsStringAttributeFromAdEntry() {
		ActiveDirectoryUser user = new ActiveDirectoryUser();
		user.setDepartment("corporate");

		assertEquals("corporate", LdapAttributeReader.getStringAttribute(user, "department"));
	}

	@Test
	@DisplayName("ldap entry: string attribute is read via @Attribute name")
	void readsStringAttributeFromLdapEntry() {
		LdapMailAccount account = new LdapMailAccount();
		account.setDescription("corporate-v2");

		assertEquals("corporate-v2", LdapAttributeReader.getStringAttribute(account, "description"));
	}

	@Test
	@DisplayName("attribute names match case-insensitively (LDAP semantics)")
	void attributeNamesMatchCaseInsensitively() {
		ActiveDirectoryUser user = new ActiveDirectoryUser();
		user.setDepartment("corporate");

		assertEquals("corporate", LdapAttributeReader.getStringAttribute(user, "DEPARTMENT"));
		assertEquals("corporate", LdapAttributeReader.getStringAttribute(user, "Department"));
	}

	@Test
	@DisplayName("unmapped attribute name -> null (not an error)")
	void unmappedAttributeNameReturnsNull() {
		ActiveDirectoryUser user = new ActiveDirectoryUser();
		user.setDepartment("corporate");

		assertNull(LdapAttributeReader.getStringAttribute(user, "extensionAttribute1"));
	}

	@Test
	@DisplayName("null entry -> null")
	void nullEntryReturnsNull() {
		assertNull(LdapAttributeReader.getStringAttribute(null, "department"));
	}

	@Test
	@DisplayName("blank attribute name -> null")
	void blankAttributeNameReturnsNull() {
		ActiveDirectoryUser user = new ActiveDirectoryUser();

		assertNull(LdapAttributeReader.getStringAttribute(user, ""));
		assertNull(LdapAttributeReader.getStringAttribute(user, null));
	}

	@Test
	@DisplayName("field without a value -> null")
	void unsetFieldReturnsNull() {
		ActiveDirectoryUser user = new ActiveDirectoryUser();

		assertNull(LdapAttributeReader.getStringAttribute(user, "department"));
	}

	@Test
	@DisplayName("blank value -> null (counts as not set)")
	void blankValueReturnsNull() {
		ActiveDirectoryUser user = new ActiveDirectoryUser();
		user.setDepartment("   ");

		assertNull(LdapAttributeReader.getStringAttribute(user, "department"));
	}

	@Test
	@DisplayName("non-string value (byte[] photo) -> null, no exception")
	void binaryValueReturnsNull() {
		ActiveDirectoryUser user = new ActiveDirectoryUser();
		user.setThumbnailPhoto(new byte[] { 1, 2, 3 });

		assertNull(LdapAttributeReader.getStringAttribute(user, "thumbnailPhoto"));
	}

	@Test
	@DisplayName("non-string value (List) -> null, no exception")
	void listValueReturnsNull() {
		LdapMailAccount account = new LdapMailAccount();
		account.setMailAddresses(java.util.List.of("a@example.com", "b@example.com"));

		assertNull(LdapAttributeReader.getStringAttribute(account, "mailAddresses"));
	}

	@Test
	@DisplayName("integer-mapped attribute -> null (not usable as a template name)")
	void integerValueReturnsNull() {
		ActiveDirectoryUser user = new ActiveDirectoryUser();
		user.setCodePage(1252);

		assertNull(LdapAttributeReader.getStringAttribute(user, "codePage"));
	}
}
