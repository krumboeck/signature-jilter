package at.universalnet.signature;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import com.sendmail.jilter.JilterStatus;
import com.sendmail.jilter.samples.standalone.ServerRunnable;

/**
 * Integration test with the REAL milter wire protocol: a ServerSocket with
 * the production ServerRunnable, driven by a raw client speaking the
 * libmilter packet format (4-byte big-endian length + command byte + data,
 * NUL-terminated strings). No Spring context — the handler is the unit-test
 * setup (stub resolver + temp template dir).
 */
class MilterProtocolIntegrationTest {

	private static final byte SMFIC_OPTNEG = 'O';
	private static final byte SMFIC_CONNECT = 'C';
	private static final byte SMFIC_HELO = 'H';
	private static final byte SMFIC_MAIL = 'M';
	private static final byte SMFIC_RCPT = 'R';
	private static final byte SMFIC_HEADER = 'L';
	private static final byte SMFIC_EOH = 'N';
	private static final byte SMFIC_BODY = 'B';
	private static final byte SMFIC_BODYEOB = 'E';
	private static final byte SMFIC_QUIT = 'Q';

	private static final byte SMFIR_CONTINUE = 'c';
	private static final byte SMFIR_REPLBODY = 'b';

	private ExecutorService executor;
	private ServerSocketChannel serverChannel;
	private Socket client;
	private MilterHandler handler;
	private Path templateDir;

	@BeforeEach
	void setUp() throws Exception {
		templateDir = Files.createTempDirectory("milter-templates");
		Files.writeString(templateDir.resolve("sig-test.txt"), "Hallo ${ldap.displayName}!", StandardCharsets.UTF_8);

		at.universalnet.signature.config.MilterHandlerProperties properties =
				new at.universalnet.signature.config.MilterHandlerProperties();
		properties.setMarkPattern("sig#(?<template>[^#]*)(#(?<mailAddress>[^#]*))?#sig");
		properties.setVarPattern("\\$\\{([^\\}]*)\\}");
		properties.setHtmlBodyStartPattern("<body[^>]*>\\s*");
		properties.setHtmlBodyEndPattern("\\s*</body>");
		properties.setDir(templateDir.toString());
		properties.setDomains("example.com");
		handler = new MilterHandler(properties, "none",
				at.universalnet.ldap.service.PersonAttributeResolverService.class.cast(
						java.lang.reflect.Proxy.newProxyInstance(
								at.universalnet.ldap.service.PersonAttributeResolverService.class.getClassLoader(),
								new Class<?>[] { at.universalnet.ldap.service.PersonAttributeResolverService.class },
								(p, m, a) -> java.util.Map.of("displayName", "Proto User"))),
				freemarkerConfig(templateDir),
				new at.universalnet.signature.service.ToDataUrlMethod(),
				new at.universalnet.signature.config.TemplatePathResolver(templateDir.toString(), ""),
				new at.universalnet.signature.service.SignaturePhotoService(
						new at.universalnet.signature.service.BLOBServiceImpl(
								new org.apache.tika.config.TikaConfig().getDetector())));
		invokePrivate(handler, "afterPropertiesSet");

		serverChannel = ServerSocketChannel.open();
		serverChannel.bind(new InetSocketAddress("localhost", 0));
		serverChannel.configureBlocking(true);
		executor = Executors.newSingleThreadExecutor();
	}

	@AfterEach
	void tearDown() throws Exception {
		if (client != null) {
			client.close();
		}
		serverChannel.close();
		executor.shutdownNow();
		executor.awaitTermination(2, TimeUnit.SECONDS);
	}

	private static freemarker.template.Configuration freemarkerConfig(Path dir) throws IOException {
		freemarker.template.Configuration cfg = new freemarker.template.Configuration(
				freemarker.template.Configuration.VERSION_2_3_34);
		cfg.setDirectoryForTemplateLoading(dir.toFile());
		cfg.setDefaultEncoding("UTF-8");
		return cfg;
	}

	private static void setField(Object target, String name, Object value) {
		try {
			java.lang.reflect.Field field = findField(target.getClass(), name);
			field.setAccessible(true);
			field.set(target, value);
		} catch (ReflectiveOperationException e) {
			throw new IllegalStateException("Cannot set field " + name, e);
		}
	}

	private static java.lang.reflect.Field findField(Class<?> type, String name) throws NoSuchFieldException {
		for (Class<?> current = type; current != null; current = current.getSuperclass()) {
			try {
				return current.getDeclaredField(name);
			} catch (NoSuchFieldException ignored) {
				// search superclass hierarchy
			}
		}
		throw new NoSuchFieldException(name);
	}

	private static void invokePrivate(Object target, String methodName) {
		try {
			java.lang.reflect.Method method = target.getClass().getDeclaredMethod(methodName);
			method.setAccessible(true);
			method.invoke(target);
		} catch (ReflectiveOperationException e) {
			throw new IllegalStateException("Cannot invoke " + methodName, e);
		}
	}

	// --- raw milter wire helpers ---------------------------------------------------

	private void sendCommand(byte command, String... nulTerminatedParts) throws IOException {
		ByteArrayOutputStream data = new ByteArrayOutputStream();
		for (String part : nulTerminatedParts) {
			if (part != null) {
				data.write(part.getBytes(StandardCharsets.US_ASCII));
			}
			data.write(0);
		}
		byte[] payload = data.toByteArray();
		ByteBuffer header = ByteBuffer.allocate(4 + 1 + payload.length);
		header.putInt(1 + payload.length);
		header.put(command);
		header.put(payload);
		header.flip();
		client.getOutputStream().write(header.array());
		client.getOutputStream().flush();
	}

	private byte[] readReply() throws IOException {
		byte[] lenBuf = readFully(4);
		int length = ((lenBuf[0] & 0xFF) << 24) | ((lenBuf[1] & 0xFF) << 16) | ((lenBuf[2] & 0xFF) << 8)
				| (lenBuf[3] & 0xFF);
		return readFully(length);
	}

	private byte[] readFully(int count) throws IOException {
		byte[] buffer = new byte[count];
		int offset = 0;
		while (offset < count) {
			int read = client.getInputStream().read(buffer, offset, count - offset);
			if (read < 0) {
				throw new IOException("EOF after " + offset + " of " + count + " bytes");
			}
			offset += read;
		}
		return buffer;
	}

	private void connectAndOptneg() throws IOException {
		// accept + ServerRunnable must run in the background — the client
		// can only connect once accept() is waiting.
		executor.submit(() -> {
			try {
				SocketChannel serverSide = serverChannel.accept();
				new ServerRunnable(serverSide, handler).run();
			} catch (IOException e) {
				// socket shutdown during teardown is expected
			}
		});

		client = new Socket();
		client.connect(new InetSocketAddress("localhost", serverChannel.socket().getLocalPort()), 5000);
		client.setSoTimeout(10_000);

		sendCommand(SMFIC_OPTNEG, "2", "0", ""); // version 2, no actions/protocol flags
		byte[] reply = readReply();
		// optneg is acknowledged with SMFIC_OPTNEG + 12 bytes (version, SMFIF_, SMFIP_)
		assertEquals(SMFIC_OPTNEG, reply[0], "optneg must be acknowledged with an option list");
		assertEquals(13, reply.length, "optneg reply: command byte + 12 option bytes");
	}

	private void runSession(String from, String contentType, String body) throws IOException {
		sendCommand(SMFIC_CONNECT, "localhost", "4", "127.0.0.1");
		assertEquals(SMFIR_CONTINUE, readReply()[0]);
		sendCommand(SMFIC_HELO, "client.example.com");
		assertEquals(SMFIR_CONTINUE, readReply()[0]);
		sendCommand(SMFIC_MAIL, from);
		assertEquals(SMFIR_CONTINUE, readReply()[0]);
		sendCommand(SMFIC_RCPT, "receiver@example.com");
		assertEquals(SMFIR_CONTINUE, readReply()[0]);
		sendCommand(SMFIC_HEADER, "Content-Type", contentType);
		assertEquals(SMFIR_CONTINUE, readReply()[0]);
		sendCommand(SMFIC_EOH);
		assertEquals(SMFIR_CONTINUE, readReply()[0]);
		sendCommand(SMFIC_BODY, body);
		assertEquals(SMFIR_CONTINUE, readReply()[0]);
		sendCommand(SMFIC_BODYEOB);
	}

	@Test
	@Timeout(30)
	@DisplayName("full milter session: body with mark is replaced over the wire")
	void fullMilterSessionReplacesMark() throws Exception {
		connectAndOptneg();
		runSession("sender@example.com", "text/plain; charset=UTF-8", "Mail body\r\nsig#sig-test#sig\r\nend");

		// replies to BODYEOB: SMFIR_REPLBODY chunks + final CONTINUE
		ByteArrayOutputStream replacedBody = new ByteArrayOutputStream();
		byte[] reply;
		boolean sawContinue = false;
		int guard = 0;
		do {
			reply = readReply();
			if (reply[0] == SMFIR_REPLBODY) {
				replacedBody.write(reply, 1, reply.length - 1);
			} else if (reply[0] == SMFIR_CONTINUE) {
				sawContinue = true;
			}
			guard++;
		} while (!sawContinue && guard < 10);

		assertTrue(sawContinue, "session must end with SMFIR_CONTINUE");
		String body = new String(replacedBody.toByteArray(), StandardCharsets.UTF_8);
		assertTrue(body.contains("Hallo Proto User!"), "replaced body: " + body);
		assertTrue(!body.contains("sig#sig-test#sig"), "mark must be gone: " + body);

		sendCommand(SMFIC_QUIT);
	}

	@Test
	@Timeout(30)
	@DisplayName("foreign domain session: no replacebody, straight CONTINUE")
	void foreignDomainSessionLeavesBodyUntouched() throws Exception {
		connectAndOptneg();
		runSession("sender@other.example", "text/plain; charset=UTF-8", "sig#sig-test#sig");
		assertEquals(SMFIR_CONTINUE, readReply()[0]);
		sendCommand(SMFIC_QUIT);
	}
}
