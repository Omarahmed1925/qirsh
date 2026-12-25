package com.qirsh;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/** A mail server that doesn't offer encryption. It remembers every line it was sent. */
public class PlainMailServer implements AutoCloseable {

    /** Which part of an email the server says no to. Like real ones, it repeats that part in its answer. */
    public enum Refuses { NOTHING, RECIPIENT, TEXT }

    private final ServerSocket server = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
    private final List<String> received = new CopyOnWriteArrayList<>();

    public PlainMailServer() throws IOException {
        this(Refuses.NOTHING);
    }

    public PlainMailServer(Refuses refuses) throws IOException {
        Thread.ofVirtual().start(() -> {
            while (!server.isClosed()) {
                try (Socket client = server.accept()) {
                    talk(client, refuses);
                } catch (IOException e) {
                    // The test closed the server, or the client hung up.
                }
            }
        });
    }

    public int port() {
        return server.getLocalPort();
    }

    public List<String> received() {
        return received;
    }

    private void talk(Socket client, Refuses refuses) throws IOException {
        var in = new BufferedReader(new InputStreamReader(client.getInputStream()));
        reply(client, "220 hello");
        boolean text = false;
        String recipient = null, link = null;
        for (String line = in.readLine(); line != null; line = in.readLine()) {
            received.add(line);
            if (text) {
                text = !line.equals(".");
                if (line.startsWith("http")) {
                    link = line;
                }
                if (!text) {
                    reply(client, refuses == Refuses.TEXT ? "554 5.7.1 " + recipient + " spam " + link : "250 taken");
                }
            } else if (line.equals("DATA")) {
                text = true;
                reply(client, "354 go on");
            } else if (line.startsWith("RCPT")) {
                recipient = line;
                reply(client, refuses == Refuses.RECIPIENT ? "550 5.1.1 " + line + " is unknown" : "250 ok");
            } else {
                reply(client, line.equals("QUIT") ? "221 bye" : "250 ok");
            }
        }
    }

    private static void reply(Socket client, String line) throws IOException {
        client.getOutputStream().write((line + "\r\n").getBytes());
    }

    @Override
    public void close() throws IOException {
        server.close();
    }
}
