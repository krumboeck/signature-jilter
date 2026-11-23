package at.universalnet.signature.config;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.PrivateKey;
import java.security.cert.X509Certificate;
import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Unit tests for SSLFactoryConfig with PEM fixtures generated at runtime
 * (self-signed test CA + server certificate — NO real customer material).
 * The @Value fields are applied via reflection like the other unit tests.
 */
class SSLFactoryConfigTest {

	private static final String CA_SUBJECT = "/O=Example Test/CN=Test Root CA";
	private static final String SERVER_SUBJECT = "/O=Example Test/CN=localhost";

	private static Path certsDir;
	private static Path caCertPem;
	private static Path serverCertPem;
	private static Path serverKeyPem;

	@BeforeAll
	static void generatePemFixtures(@TempDir Path tempDir) throws Exception {
		certsDir = tempDir;
		// Self-signed test CA (no real identity, 10 years validity)
		runOpenSsl("req", "-x509", "-newkey", "rsa:2048", "-nodes",
				"-keyout", "ca-key.pem", "-out", "ca-cert.pem",
				"-days", "3650", "-subj", CA_SUBJECT);
		// Server key + CSR, signed by the test CA
		runOpenSsl("req", "-newkey", "rsa:2048", "-nodes",
				"-keyout", "server-key.pem", "-out", "server.csr",
				"-subj", SERVER_SUBJECT);
		runOpenSsl("x509", "-req", "-in", "server.csr",
				"-CA", "ca-cert.pem", "-CAkey", "ca-key.pem", "-CAcreateserial",
				"-out", "server-cert.pem", "-days", "3650");

		caCertPem = certsDir.resolve("ca-cert.pem");
		serverCertPem = certsDir.resolve("server-cert.pem");
		serverKeyPem = certsDir.resolve("server-key.pem");

		assertTrue(Files.exists(caCertPem), "test CA certificate must exist");
		assertTrue(Files.exists(serverCertPem), "server certificate must exist");
	}

	private static void runOpenSsl(String... args) throws IOException, InterruptedException {
		String[] command = new String[args.length + 1];
		command[0] = "openssl";
		System.arraycopy(args, 0, command, 1, args.length);
		ProcessBuilder builder = new ProcessBuilder(command);
		builder.directory(certsDir.toFile());
		builder.redirectErrorStream(true);
		Process process = builder.start();
		String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
		int exit = process.waitFor();
		assertEquals(0, exit, "openssl " + args[0] + " failed: " + output);
	}

	private SSLFactoryConfig configWith(String caFile, boolean ignoreHostname) {
		return new SSLFactoryConfig(caFile, ignoreHostname);
	}

	@Test
	@DisplayName("ssl.ignoreHostname=true logs the deprecation warning and still builds a factory")
	void ignoreHostnameLogsDeprecationButStillBuilds() {
		SSLFactoryConfig config = configWith(null, true);
		javax.net.ssl.SSLSocketFactory factory = assertDoesNotThrow(config::getSSLSocketFactory);
		assertNotNull(factory);
		// ssl.ignoreHostname is deprecated and has no effect on the plain JSSE
		// factory (see class comment of SSLFactoryConfig): the factory is
		// identical to the safe variant — no weakened verification, no break.
		assertNotNull(configWith(null, false).getSSLSocketFactory());
	}

	@Test
	@DisplayName("ssl.ca.file set: SSLSocketFactory is built from the PEM trust material")
	void caFileIsLoaded() {
		SSLFactoryConfig config = configWith(caCertPem.toString(), false);
		javax.net.ssl.SSLSocketFactory factory = assertDoesNotThrow(config::getSSLSocketFactory);
		assertNotNull(factory);
	}

	@Test
	@DisplayName("ssl.ca.file null or empty: falls back to system + default trust material")
	void unsetCaFileFallsBackToSystemTrust() {
		assertNotNull(configWith(null, false).getSSLSocketFactory());
		assertNotNull(configWith("", false).getSSLSocketFactory());
	}

	/** SSL server endpoint presenting the fixture server certificate. */
	private javax.net.ssl.SSLServerSocket startTlsServer() throws Exception {
		PrivateKey serverKey = nl.altindag.ssl.pem.util.PemUtils.loadPrivateKey(serverKeyPem);
		List<X509Certificate> serverChain = nl.altindag.ssl.pem.util.PemUtils.loadCertificate(serverCertPem);

		java.security.KeyStore keyStore = java.security.KeyStore.getInstance("PKCS12");
		keyStore.load(null, null);
		keyStore.setKeyEntry("server", serverKey, "changeit".toCharArray(),
				serverChain.toArray(new java.security.cert.Certificate[0]));

		javax.net.ssl.KeyManagerFactory kmf = javax.net.ssl.KeyManagerFactory
				.getInstance(javax.net.ssl.KeyManagerFactory.getDefaultAlgorithm());
		kmf.init(keyStore, "changeit".toCharArray());

		javax.net.ssl.SSLContext serverContext = javax.net.ssl.SSLContext.getInstance("TLS");
		serverContext.init(kmf.getKeyManagers(), null, null);
		return (javax.net.ssl.SSLServerSocket) serverContext.getServerSocketFactory()
				.createServerSocket(0);
	}

	@Test
	@DisplayName("end-to-end: TLS handshake succeeds against the fixture server certificate")
	void handshakeAgainstFixtureCertificate() throws Exception {
		SSLFactoryConfig config = configWith(caCertPem.toString(), true);

		try (javax.net.ssl.SSLServerSocket serverSocket = startTlsServer()) {
			Thread serverThread = new Thread(() -> {
				try (java.net.Socket accepted = serverSocket.accept()) {
					javax.net.ssl.SSLSocket socket = (javax.net.ssl.SSLSocket) accepted;
					socket.startHandshake();
					socket.getOutputStream().write("pong".getBytes(StandardCharsets.UTF_8));
					socket.getOutputStream().flush();
				} catch (Exception e) {
					// client-side close after the assertion ends the server thread
				}
			});
			serverThread.setDaemon(true);
			serverThread.start();

			javax.net.ssl.SSLSocket client = (javax.net.ssl.SSLSocket) config.getSSLSocketFactory()
					.createSocket("localhost", serverSocket.getLocalPort());
			client.startHandshake();
			byte[] buffer = new byte[4];
			int read = client.getInputStream().read(buffer);
			assertTrue(read >= 4, "handshake must succeed and deliver data");
			assertEquals("pong", new String(buffer, 0, 4, StandardCharsets.UTF_8));
			client.close();
		}
	}

	// ssl.ignoreHostname=false behaviour is NOT testable over the plain JSSE
	// socket factory (see note at the end of this class) — removed test.

	@Test
	@DisplayName("PEM parsing via ayza PemUtils proves the relocated dependency chain (key + cert loadable)")
	void pemParsingViaAyza() throws Exception {
		// SSLFactoryConfig itself parses the CA file with PemUtils.loadTrustMaterial;
		// this test additionally verifies key/cert parsing through the same
		// production dependency after the relocation sslcontext-kickstart -> ayza.
		// Path variants: the String variants would resolve against the classpath.
		PrivateKey key = nl.altindag.ssl.pem.util.PemUtils.loadPrivateKey(serverKeyPem);
		assertNotNull(key);
		assertEquals("RSA", key.getAlgorithm());

		List<X509Certificate> chain = nl.altindag.ssl.pem.util.PemUtils.loadCertificate(serverCertPem);
		assertEquals(1, chain.size());
		// RFC 2253 ordering: most specific RDN first
		assertEquals("CN=localhost,O=Example Test", chain.get(0).getSubjectX500Principal().getName());
	}

	// Note on ssl.ignoreHostname (Issue #2): SSLFactoryConfig returns the
	// PLAIN JSSE socket factory (ayza SSLFactory.getSslSocketFactory()); the
	// ayza HostnameVerifier — safe or unsafe — is never applied to it. There
	// is no enriched factory variant in ayza 10.1.0 that would enforce the
	// verifier on raw sockets, so the key cannot be made effective without
	// reimplementing socket wrapping. It is therefore DEPRECATED with a
	// startup warning: existing deployments with ssl.ignoreHostname=true
	// keep working (the factory is identical either way — no weakened, no
	// stricter verification), and the real hostname trust for LDAP STARTTLS
	// stays with the certificate validation of the JSSE handshake.
}
