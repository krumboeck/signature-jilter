package at.universalnet.ldap;

import java.io.InputStream;
import java.lang.reflect.Field;

import com.unboundid.ldap.listener.InMemoryDirectoryServer;
import com.unboundid.ldap.sdk.Entry;
import com.unboundid.ldif.LDIFReader;

/**
 * Shared helpers for the embedded UnboundID LDAP tests: schema extension
 * (custom attribute mailAddresses + minimal AD schema) and server unwrap.
 * Public because the integration test in at.universalnet.signature reuses it.
 */
public final class LdapSchemaSupport {

	private LdapSchemaSupport() {
		throw new UnsupportedOperationException();
	}

	/** Standard schema extended by the custom attribute mailAddresses and a minimal AD schema. */
	public static com.unboundid.ldap.sdk.schema.Schema extendedSchema() {
		try {
			com.unboundid.ldap.sdk.Entry schemaEntry = new com.unboundid.ldap.sdk.Entry(
					"dn: cn=schema-extension,dc=example,dc=com",
					"objectClass: top",
					"objectClass: ldapSubEntry",
					"objectClass: extensibleObject",
					// custom multi-valued mail list of the ldap branch
					"attributeTypes: ( 1.3.6.1.4.1.99999.1.1 NAME 'mailAddresses' "
							+ "DESC 'All mail addresses of an account' EQUALITY caseIgnoreMatch "
							+ "SUBSTR caseIgnoreSubstringsMatch SYNTAX 1.3.6.1.4.1.1466.115.121.1.15 )",
					// Active Directory attributes used by the ad branch
					"attributeTypes: ( 1.2.840.113556.1.4.221 NAME 'sAMAccountName' "
							+ "EQUALITY caseIgnoreMatch SYNTAX 1.3.6.1.4.1.1466.115.121.1.15 )",
					"attributeTypes: ( 1.2.840.113556.1.4.66 NAME 'userPrincipalName' "
							+ "EQUALITY caseIgnoreMatch SYNTAX 1.3.6.1.4.1.1466.115.121.1.15 )",
					"attributeTypes: ( 1.2.840.113556.1.4.773 NAME 'proxyAddresses' "
							+ "EQUALITY caseIgnoreMatch SYNTAX 1.3.6.1.4.1.1466.115.121.1.15 )",
					"attributeTypes: ( 1.2.840.113556.1.4.700 NAME 'name' "
							+ "EQUALITY caseIgnoreMatch SYNTAX 1.3.6.1.4.1.1466.115.121.1.15 )",
					"attributeTypes: ( 1.2.840.113556.1.2.4.25 NAME 'company' "
							+ "EQUALITY caseIgnoreMatch SYNTAX 1.3.6.1.4.1.1466.115.121.1.15 )",
					"attributeTypes: ( 1.2.840.113556.1.2.4.821 NAME 'department' "
							+ "EQUALITY caseIgnoreMatch SYNTAX 1.3.6.1.4.1.1466.115.121.1.15 )",
					"attributeTypes: ( 1.2.840.113556.1.2.4.59 NAME 'streetAddress' "
							+ "EQUALITY caseIgnoreMatch SYNTAX 1.3.6.1.4.1.1466.115.121.1.15 )",
					// Active Directory object class user
					"objectClasses: ( 1.2.840.113556.1.5.6 NAME 'user' SUP organizationalPerson "
							+ "STRUCTURAL MAY ( sAMAccountName $ userPrincipalName $ proxyAddresses $ name $ "
							+ "company $ department $ streetAddress $ title $ displayName $ givenName $ mail $ "
							+ "telephoneNumber $ l $ postalCode ) )");
			com.unboundid.ldap.sdk.schema.Schema extension = com.unboundid.ldap.sdk.schema.Schema
					.parseSchemaEntry(schemaEntry);
			return com.unboundid.ldap.sdk.schema.Schema.mergeSchemas(
					com.unboundid.ldap.sdk.schema.Schema.getDefaultStandardSchema(), extension);
		} catch (Exception e) {
			throw new IllegalStateException("Cannot build extended schema", e);
		}
	}

	/** Unwraps the InMemoryDirectoryServer from the spring-ldap-test wrapper. */
	public static InMemoryDirectoryServer unwrap(
			org.springframework.ldap.test.unboundid.EmbeddedLdapServer server) throws Exception {
		Field field = org.springframework.ldap.test.unboundid.EmbeddedLdapServer.class
				.getDeclaredField("directoryServer");
		field.setAccessible(true);
		return (InMemoryDirectoryServer) field.get(server);
	}

	/** Imports testdata.ldif from the test classpath into the server. */
	public static void importLdif(InMemoryDirectoryServer directoryServer) throws Exception {
		try (InputStream is = LdapSchemaSupport.class.getClassLoader().getResourceAsStream("testdata.ldif")) {
			if (is == null) {
				throw new IllegalStateException("testdata.ldif must be on the test classpath");
			}
			LDIFReader reader = new LDIFReader(is);
			Entry entry;
			while ((entry = reader.readEntry()) != null) {
				directoryServer.add(entry);
			}
		}
	}
}
