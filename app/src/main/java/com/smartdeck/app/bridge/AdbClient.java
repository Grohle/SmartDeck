package com.smartdeck.app.bridge;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.cert.X509Certificate;
import java.security.interfaces.RSAPublicKey;
import java.util.Base64;

import javax.net.ssl.KeyManager;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509ExtendedKeyManager;
import javax.net.ssl.X509TrustManager;

/**
 * Cliente minimo del protocolo de adb, para que la app hable con el servicio de depuracion de
 * la propia tablet (127.0.0.1) y arranque el puente sin PC. Solo lo necesario: conectar,
 * autenticarse con una clave RSA y ejecutar un comando de shell.
 *
 * Admite las dos variantes del servicio: la clasica por TCP (puerto 5555, "adb tcpip") y la de
 * "Depuracion inalambrica", que cifra con TLS y pide la clave del cliente como certificado.
 * No depende de clases de Android: se puede probar tal cual en un PC.
 */
public final class AdbClient implements Closeable {
    private static final int A_CNXN = 0x4e584e43;
    private static final int A_AUTH = 0x48545541;
    private static final int A_OPEN = 0x4e45504f;
    private static final int A_OKAY = 0x59414b4f;
    private static final int A_CLSE = 0x45534c43;
    private static final int A_WRTE = 0x45545257;
    private static final int A_STLS = 0x534c5453;
    private static final int VERSION = 0x01000000;
    private static final int MAX_DATA = 256 * 1024;

    /** Cabecera DER de un resumen SHA-1: adb firma el testigo como si ya fuera un SHA-1. */
    private static final byte[] SHA1_PREFIX = {
            0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e, 0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14};

    /** El servicio no conoce la clave y no se ha querido mostrar el aviso de confirmacion. */
    public static final class UnknownKeyException extends IOException {
        public UnknownKeyException() {
            super("clave no autorizada");
        }
    }

    /** El servicio pide confirmar la clave en pantalla ("¿Permitir depuracion?"). */
    public interface Prompt {
        void waitingForUser();
    }

    private final Socket socket;
    private InputStream in;
    private OutputStream out;
    private int nextLocal = 1;

    private AdbClient(Socket socket) throws IOException {
        this.socket = socket;
        this.in = socket.getInputStream();
        this.out = socket.getOutputStream();
    }

    /**
     * Conecta y se autentica. [name] es la etiqueta con la que la clave aparece en el aviso del
     * sistema. Si la clave aun no esta autorizada, el sistema muestra su aviso y esto espera
     * hasta [promptTimeoutMs] a que el usuario acepte.
     */
    public static AdbClient connect(String host, int port, PrivateKey key, RSAPublicKey pub, X509Certificate cert,
                                    String name, int timeoutMs, int promptTimeoutMs, Prompt prompt) throws Exception {
        Socket s = new Socket();
        s.setTcpNoDelay(true);
        s.connect(new InetSocketAddress(host, port), timeoutMs);
        s.setSoTimeout(timeoutMs);
        AdbClient c = new AdbClient(s);
        try {
            c.send(A_CNXN, VERSION, MAX_DATA, "host::\0".getBytes(StandardCharsets.UTF_8));
            boolean signed = false;
            while (true) {
                Message m = c.read();
                if (m.cmd == A_CNXN) return c;
                if (m.cmd == A_STLS) {
                    c.send(A_STLS, VERSION, 0, new byte[0]);
                    c.startTls(host, port, key, cert);
                } else if (m.cmd == A_AUTH && m.arg0 == 1) {
                    if (!signed) {
                        signed = true;
                        Signature sig = Signature.getInstance("NONEwithRSA");
                        sig.initSign(key);
                        sig.update(SHA1_PREFIX);
                        sig.update(m.data);
                        c.send(A_AUTH, 2, 0, sig.sign());
                    } else {
                        // Clave desconocida: se envia la publica y el sistema pregunta al usuario.
                        // Sin [prompt] no se pregunta: cada pregunta deja un aviso en pantalla, y
                        // quien llama decide cuando es razonable molestar.
                        if (prompt == null) throw new UnknownKeyException();
                        prompt.waitingForUser();
                        s.setSoTimeout(promptTimeoutMs);
                        c.send(A_AUTH, 3, 0, (encodePublicKey(pub) + " " + name + "\0").getBytes(StandardCharsets.UTF_8));
                    }
                } else {
                    throw new IOException("respuesta inesperada " + Integer.toHexString(m.cmd));
                }
            }
        } catch (Exception e) {
            c.close();
            throw e;
        }
    }

    private void startTls(String host, int port, final PrivateKey key, final X509Certificate cert) throws Exception {
        if (cert == null) throw new IOException("el servicio exige TLS y no hay certificado");
        KeyManager km = new X509ExtendedKeyManager() {
            @Override public String chooseClientAlias(String[] t, java.security.Principal[] i, Socket s) { return "smartdeck"; }
            @Override public String chooseEngineClientAlias(String[] t, java.security.Principal[] i, javax.net.ssl.SSLEngine e) { return "smartdeck"; }
            @Override public String chooseServerAlias(String t, java.security.Principal[] i, Socket s) { return null; }
            @Override public String[] getClientAliases(String t, java.security.Principal[] i) { return new String[]{"smartdeck"}; }
            @Override public String[] getServerAliases(String t, java.security.Principal[] i) { return null; }
            @Override public X509Certificate[] getCertificateChain(String alias) { return new X509Certificate[]{cert}; }
            @Override public PrivateKey getPrivateKey(String alias) { return key; }
        };
        // El servicio de la propia tablet no tiene un certificado que comprobar: quien autentica es
        // el, comparando nuestra clave con las autorizadas.
        TrustManager tm = new X509TrustManager() {
            @Override public void checkClientTrusted(X509Certificate[] c, String a) { }
            @Override public void checkServerTrusted(X509Certificate[] c, String a) { }
            @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
        };
        SSLContext ctx = SSLContext.getInstance("TLSv1.3");
        ctx.init(new KeyManager[]{km}, new TrustManager[]{tm}, null);
        SSLSocket tls = (SSLSocket) ctx.getSocketFactory().createSocket(socket, host, port, true);
        tls.setUseClientMode(true);
        tls.startHandshake();
        in = tls.getInputStream();
        out = tls.getOutputStream();
    }

    /** Ejecuta un comando de shell y devuelve su salida (stdout y stderr mezclados). */
    public String shell(String command, int timeoutMs) throws IOException {
        return service("shell:" + command, timeoutMs);
    }

    /**
     * Abre un servicio de adb por su nombre ("shell:...", "tcpip:5555"...) y devuelve lo que
     * responde hasta que lo cierra.
     */
    public String service(String name, int timeoutMs) throws IOException {
        socket.setSoTimeout(timeoutMs);
        int local = nextLocal++;
        send(A_OPEN, local, 0, (name + "\0").getBytes(StandardCharsets.UTF_8));
        ByteArrayOutputStream result = new ByteArrayOutputStream();
        int remote = 0;
        while (true) {
            Message m = read();
            if (m.arg1 != local && m.cmd != A_CLSE) continue;
            if (m.cmd == A_OKAY) {
                remote = m.arg0;
            } else if (m.cmd == A_WRTE) {
                remote = m.arg0;
                result.write(m.data);
                send(A_OKAY, local, remote, new byte[0]);
            } else if (m.cmd == A_CLSE) {
                if (m.arg1 != local) continue;
                send(A_CLSE, local, m.arg0, new byte[0]);
                break;
            }
        }
        return new String(result.toByteArray(), StandardCharsets.UTF_8);
    }

    @Override
    public void close() {
        try {
            socket.close();
        } catch (IOException ignored) {
        }
    }

    // ------------------------------------------------------------------ mensajes

    private static final class Message {
        int cmd, arg0, arg1;
        byte[] data;
    }

    private void send(int cmd, int arg0, int arg1, byte[] data) throws IOException {
        int sum = 0;
        for (byte b : data) sum += b & 0xff;
        ByteBuffer b = ByteBuffer.allocate(24 + data.length).order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(cmd).putInt(arg0).putInt(arg1).putInt(data.length).putInt(sum).putInt(~cmd);
        b.put(data);
        out.write(b.array());
        out.flush();
    }

    private Message read() throws IOException {
        DataInputStream d = new DataInputStream(in);
        byte[] head = new byte[24];
        d.readFully(head);
        ByteBuffer b = ByteBuffer.wrap(head).order(ByteOrder.LITTLE_ENDIAN);
        Message m = new Message();
        m.cmd = b.getInt();
        m.arg0 = b.getInt();
        m.arg1 = b.getInt();
        int length = b.getInt();
        if (length < 0 || length > 4 * 1024 * 1024) throw new IOException("mensaje de tamano invalido");
        m.data = new byte[length];
        d.readFully(m.data);
        return m;
    }

    // ------------------------------------------------------------------ claves

    /** Clave publica en el formato propio de adb (estructura RSAPublicKey de mincrypt, en base64). */
    public static String encodePublicKey(RSAPublicKey pub) {
        final int words = 64; // 2048 bits
        BigInteger n = pub.getModulus();
        BigInteger r32 = BigInteger.ONE.shiftLeft(32);
        BigInteger rr = BigInteger.ONE.shiftLeft(words * 32).modPow(BigInteger.valueOf(2), n);
        BigInteger n0inv = n.mod(r32).modInverse(r32).negate().mod(r32);
        ByteBuffer b = ByteBuffer.allocate(4 + 4 + words * 4 * 2 + 4).order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(words);
        b.putInt(n0inv.intValue());
        putWords(b, n, words);
        putWords(b, rr, words);
        b.putInt(pub.getPublicExponent().intValue());
        return Base64.getEncoder().encodeToString(b.array());
    }

    private static void putWords(ByteBuffer b, BigInteger value, int words) {
        BigInteger mask = BigInteger.ONE.shiftLeft(32).subtract(BigInteger.ONE);
        for (int i = 0; i < words; i++) {
            b.putInt(value.and(mask).intValue());
            value = value.shiftRight(32);
        }
    }

    /**
     * Certificado X.509 autofirmado para la clave, que es lo que pide la variante con TLS. Se
     * construye a mano (DER) para no depender de bibliotecas que Android no trae.
     */
    public static X509Certificate selfSigned(PrivateKey key, RSAPublicKey pub, String commonName) throws Exception {
        byte[] sha256WithRsa = seq(oid(new int[]{1, 2, 840, 113549, 1, 1, 11}), new byte[]{0x05, 0x00});
        byte[] name = seq(set(seq(oid(new int[]{2, 5, 4, 3}), tag(0x0c, commonName.getBytes(StandardCharsets.UTF_8)))));
        byte[] validity = seq(utcTime("200101000000Z"), utcTime("491231235959Z"));
        byte[] tbs = seq(
                tag(0xa0, tag(0x02, new byte[]{2})),
                tag(0x02, new byte[]{1}),
                sha256WithRsa, name, validity, name,
                pub.getEncoded());
        Signature s = Signature.getInstance("SHA256withRSA");
        s.initSign(key);
        s.update(tbs);
        byte[] sig = s.sign();
        byte[] bits = new byte[sig.length + 1];
        System.arraycopy(sig, 0, bits, 1, sig.length);
        byte[] der = seq(tbs, sha256WithRsa, tag(0x03, bits));
        return (X509Certificate) java.security.cert.CertificateFactory.getInstance("X.509")
                .generateCertificate(new java.io.ByteArrayInputStream(der));
    }

    private static byte[] tag(int tag, byte[] content) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        o.write(tag);
        int n = content.length;
        if (n < 0x80) {
            o.write(n);
        } else if (n < 0x100) {
            o.write(0x81);
            o.write(n);
        } else {
            o.write(0x82);
            o.write(n >> 8);
            o.write(n & 0xff);
        }
        o.write(content, 0, n);
        return o.toByteArray();
    }

    private static byte[] seq(byte[]... parts) {
        return tag(0x30, concat(parts));
    }

    private static byte[] set(byte[]... parts) {
        return tag(0x31, concat(parts));
    }

    private static byte[] concat(byte[]... parts) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        for (byte[] p : parts) o.write(p, 0, p.length);
        return o.toByteArray();
    }

    private static byte[] utcTime(String t) {
        return tag(0x17, t.getBytes(StandardCharsets.US_ASCII));
    }

    private static byte[] oid(int[] arcs) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        o.write(arcs[0] * 40 + arcs[1]);
        for (int i = 2; i < arcs.length; i++) {
            int v = arcs[i];
            int count = 1;
            for (int x = v >> 7; x > 0; x >>= 7) count++;
            for (int k = count - 1; k >= 0; k--) o.write(((v >> (7 * k)) & 0x7f) | (k > 0 ? 0x80 : 0));
        }
        return tag(0x06, o.toByteArray());
    }
}
