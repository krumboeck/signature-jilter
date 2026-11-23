package at.universalnet.ldap.service;

import java.util.Objects;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import at.universalnet.ldap.api.main.repo.ActiveDirectoryUserRepository;
import at.universalnet.ldap.api.main.repo.LdapMailAccountRepository;

@Service
public class PersonAttributeResolverServiceImpl implements PersonAttributeResolverService {

	private static final Logger LOG = LoggerFactory.getLogger(PersonAttributeResolverServiceImpl.class);

	private static final String LDAP_OBJECT_TYPE_ACTIVE_DIRECTORY = "ad";
	private static final String LDAP_OBJECT_TYPE_LDAP = "ldap";

	private final String ldapObjectType;
	private final ActiveDirectoryUserRepository activeDirectoryUserRepository;
	private final LdapMailAccountRepository ldapMailAccountRepository;

	public PersonAttributeResolverServiceImpl(
			@Value("${ldap.object.type:default}") String ldapObjectType,
			ActiveDirectoryUserRepository activeDirectoryUserRepository,
			LdapMailAccountRepository ldapMailAccountRepository) {
		this.ldapObjectType = ldapObjectType;
		this.activeDirectoryUserRepository = activeDirectoryUserRepository;
		this.ldapMailAccountRepository = ldapMailAccountRepository;
	}

	@Override
	public Object getPersonAttributesByMail(String mailAddress) {
		if (LDAP_OBJECT_TYPE_LDAP.equals(ldapObjectType)) {
			return ldapMailAccountRepository.findByMail(mailAddress);
		}
		if (LDAP_OBJECT_TYPE_ACTIVE_DIRECTORY.equals(ldapObjectType)) {
			return activeDirectoryUserRepository.findByMail(mailAddress);
		}
		LOG.debug("ldap.object.type not set to a known value -> Fallback to \"ad\": " + Objects.toString(ldapObjectType, "<null>"));
		return activeDirectoryUserRepository.findByMail(mailAddress);
	}

}
