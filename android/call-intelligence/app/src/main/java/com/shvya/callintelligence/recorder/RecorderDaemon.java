package com.shvya.callintelligence.recorder;

import android.content.Context;
import android.media.MediaRecorder;
import android.os.Build;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

/** Runs as the paired shell user, with a single authenticated, loopback-only control channel. */
public final class RecorderDaemon {
    private static final long MAX_AUDIO = 16L * 1024 * 1024;
    private final byte[] secret;
    private final File directory;
    private MediaRecorder recorder;
    private String activeId = "";
    private long startedAt;
    private long lastContact = System.currentTimeMillis();
    private String status = "ready";
    private final Context shellContext;

    private RecorderDaemon(String token) throws Exception {
        if (!token.matches("[a-f0-9]{64}")) throw new IllegalArgumentException("Invalid token");
        secret = token.getBytes(StandardCharsets.US_ASCII);
        directory = new File("/data/local/tmp/shvya-recorder-" + token.substring(0, 16));
        if (!directory.mkdir() && !directory.isDirectory()) throw new IOException("Storage unavailable");
        directory.setReadable(false, false);
        directory.setWritable(false, false);
        directory.setExecutable(false, false);
        directory.setReadable(true, true);
        directory.setWritable(true, true);
        directory.setExecutable(true, true);
        Class<?> threadClass = Class.forName("android.app.ActivityThread");
        Object thread = threadClass.getMethod("systemMain").invoke(null);
        Context system = (Context) threadClass.getMethod("getSystemContext").invoke(thread);
        shellContext = system.createPackageContext("com.android.shell", 0);
        // A killed recorder cannot promise that an unfinished MPEG-4 file is playable.
        File[] abandoned = directory.listFiles((dir, name) -> name.endsWith(".partial"));
        if (abandoned != null && abandoned.length > 0) status = "interrupted_recording";
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 2 || android.os.Process.myUid() != 2000) return;
        int port = Integer.parseInt(args[0]);
        if (port < 1024 || port > 65535) return;
        android.os.Looper.prepareMainLooper();
        RecorderDaemon daemon = new RecorderDaemon(args[1]);
        try (ServerSocket server = new ServerSocket(port, 2, InetAddress.getByName("127.0.0.1"))) {
            server.setSoTimeout(1000);
            while (System.currentTimeMillis() - daemon.lastContact < 90_000) {
                try (Socket client = server.accept()) {
                    client.setSoTimeout(5000);
                    daemon.handle(client);
                } catch (SocketTimeoutException ignored) {
                    // Bound process lifetime after the visible app service disappears.
                } catch (Exception ignored) {
                    // A malformed request must not kill an active recording.
                }
                if (daemon.recorder != null && new File(daemon.directory, daemon.activeId + ".partial").length() >= MAX_AUDIO) {
                    daemon.finish(false);
                    daemon.status = "recording_size_limit";
                }
            }
        } finally {
            daemon.finish(false);
        }
    }

    private void handle(Socket client) throws Exception {
        DataInputStream input = new DataInputStream(client.getInputStream());
        DataOutputStream output = new DataOutputStream(client.getOutputStream());
        if (!RecorderAuthentication.server(input, output, secret)) return;
        lastContact = System.currentTimeMillis();
        String command = input.readUTF();
        if ("start".equals(command)) {
            String id = UUID.fromString(input.readUTF()).toString();
            if (recorder != null && !activeId.equals(id)) {
                output.writeUTF("busy");
                return;
            }
            if (recorder == null) begin(id);
            output.writeUTF(status);
        } else if ("stop".equals(command)) {
            String id = UUID.fromString(input.readUTF()).toString();
            if (activeId.equals(id)) finish(true);
            output.writeUTF(status);
        } else if ("status".equals(command)) {
            output.writeUTF(status);
        } else if ("list".equals(command)) {
            JSONArray recordings = new JSONArray();
            File[] files = directory.listFiles((dir, name) -> name.endsWith(".json"));
            if (files != null) for (File file : files) {
                if (recordings.length() >= 32) break;
                try (FileInputStream stream = new FileInputStream(file)) {
                    byte[] bytes = new byte[4096];
                    int count = stream.read(bytes);
                    if (count > 0) recordings.put(new JSONObject(new String(bytes, 0, count, StandardCharsets.UTF_8)));
                }
            }
            output.writeUTF(recordings.toString());
        } else if ("fetch".equals(command)) {
            String id = UUID.fromString(input.readUTF()).toString();
            File file = new File(directory, id + ".m4a");
            long length = file.isFile() ? file.length() : 0;
            if (length <= 0 || length > MAX_AUDIO) { output.writeInt(0); return; }
            output.writeInt((int) length);
            try (FileInputStream stream = new FileInputStream(file)) {
                byte[] buffer = new byte[8192];
                int count;
                while ((count = stream.read(buffer)) >= 0) output.write(buffer, 0, count);
            }
        } else if ("ack".equals(command)) {
            String id = UUID.fromString(input.readUTF()).toString();
            new File(directory, id + ".m4a").delete();
            new File(directory, id + ".json").delete();
            output.writeUTF("acknowledged");
        } else if ("shutdown".equals(command)) {
            finish(false);
            lastContact = 0;
            output.writeUTF("stopped");
        }
        output.flush();
    }

    @SuppressWarnings("deprecation")
    private void begin(String id) {
        File[] retained = directory.listFiles((dir, name) -> name.endsWith(".m4a") || name.endsWith(".partial"));
        if (retained != null && retained.length >= 32) {
            status = "storage_queue_full";
            return;
        }
        File destination = new File(directory, id + ".partial");
        MediaRecorder candidate = null;
        try {
            candidate = Build.VERSION.SDK_INT >= 31 ? new MediaRecorder(shellContext) : new MediaRecorder();
            candidate.setAudioSource(MediaRecorder.AudioSource.VOICE_CALL);
            candidate.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
            candidate.setAudioEncoder(MediaRecorder.AudioEncoder.AAC);
            candidate.setAudioChannels(1);
            candidate.setAudioSamplingRate(16000);
            candidate.setAudioEncodingBitRate(32000);
            candidate.setOutputFile(destination.getAbsolutePath());
            candidate.prepare();
            candidate.start();
            recorder = candidate;
            activeId = id;
            startedAt = System.currentTimeMillis();
            status = "recording";
        } catch (Exception error) {
            if (candidate != null) candidate.release();
            destination.delete();
            status = "capture_unavailable";
        }
    }

    private void finish(boolean completed) {
        if (recorder == null) return;
        boolean finalized = false;
        try {
            recorder.stop();
            finalized = true;
        } catch (RuntimeException ignored) {
            status = "capture_failed";
        } finally {
            recorder.release();
            recorder = null;
        }
        File partial = new File(directory, activeId + ".partial");
        try {
            if (completed && finalized && partial.length() > 0 && partial.length() <= MAX_AUDIO) {
                File audio = new File(directory, activeId + ".m4a");
                if (!partial.renameTo(audio)) throw new IOException("Cannot finalize audio");
                JSONObject metadata = new JSONObject().put("id", activeId)
                    .put("started_at", startedAt).put("ended_at", System.currentTimeMillis());
                File temp = new File(directory, activeId + ".json.tmp");
                try (FileOutputStream stream = new FileOutputStream(temp)) {
                    stream.write(metadata.toString().getBytes(StandardCharsets.UTF_8));
                    stream.getFD().sync();
                }
                if (!temp.renameTo(new File(directory, activeId + ".json"))) throw new IOException("Cannot finalize metadata");
                status = "ready";
            } else {
                partial.delete();
                status = "interrupted_recording";
            }
        } catch (Exception ignored) {
            status = "capture_failed";
        }
        activeId = "";
    }
}
