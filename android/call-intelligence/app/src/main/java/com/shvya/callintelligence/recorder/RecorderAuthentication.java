package com.shvya.callintelligence.recorder;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** Mutual authentication without disclosing the daemon credential to a port impersonator. */
public final class RecorderAuthentication {
    private RecorderAuthentication() {}

    private static byte[] proof(byte[] key, String role, byte[] client, byte[] server) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key, "HmacSHA256"));
        mac.update(role.getBytes(StandardCharsets.US_ASCII));
        mac.update(client);
        return mac.doFinal(server);
    }

    public static void client(DataInputStream input, DataOutputStream output, byte[] key) throws Exception {
        byte[] client = new byte[32];
        new SecureRandom().nextBytes(client);
        output.write(client);
        output.flush();
        byte[] server = new byte[32];
        byte[] received = new byte[32];
        input.readFully(server);
        input.readFully(received);
        if (!MessageDigest.isEqual(received, proof(key, "server", client, server))) {
            throw new IOException("Recorder authentication failed");
        }
        output.write(proof(key, "client", client, server));
        output.flush();
    }

    public static boolean server(DataInputStream input, DataOutputStream output, byte[] key) throws Exception {
        byte[] client = new byte[32];
        input.readFully(client);
        byte[] server = new byte[32];
        new SecureRandom().nextBytes(server);
        output.write(server);
        output.write(proof(key, "server", client, server));
        output.flush();
        byte[] received = new byte[32];
        input.readFully(received);
        return MessageDigest.isEqual(received, proof(key, "client", client, server));
    }
}
