package me.roundaround.allay.auth;

import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetSocketAddress;

/**
 * Minimal localhost HTTP server for hermetic Microsoft / Xbox Live /
 * Mojang API tests. Binds to a random port on 127.0.0.1 so parallel
 * test execution doesn't collide. Mirrors the
 * {@code me.roundaround.allay.game.LocalHttpServer} pattern; the
 * duplication is intentional (each pattern lives in a test-package-
 * private fixture rather than sharing a public test-utility surface).
 */
final class LocalHttpServer implements AutoCloseable {

    private final HttpServer server;

    LocalHttpServer() throws IOException {
        this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        this.server.start();
    }

    void route(String path, HttpHandler handler) {
        server.createContext(path, handler);
    }

    String urlFor(String path) {
        return "http://127.0.0.1:" + server.getAddress().getPort() + path;
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
