package com.modelsoft.quran;

import android.app.Application;
import android.content.SharedPreferences;
import android.content.res.AssetFileDescriptor;
import android.content.res.AssetManager;

import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;

public final class QuranApplication extends Application {
    private static final String PREFS_NAME = "quran_reader_prefs";
    private static final String STATE_KEY = "reader_state";

    private QuranLocalServer server;

    @Override
    public void onCreate() {
        super.onCreate();
        final AssetManager am = getAssets();
        final SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);

        QuranLocalServer.AssetSource assetSource = new QuranLocalServer.AssetSource() {
            @Override
            public boolean exists(String assetPath) {
                try (AssetFileDescriptor afd = am.openFd(assetPath)) {
                    return afd.getLength() >= 0;
                } catch (IOException e) {
                    try (InputStream ignored = am.open(assetPath)) {
                        return true;
                    } catch (IOException ex) {
                        return false;
                    }
                }
            }

            @Override
            public long length(String assetPath) {
                try (AssetFileDescriptor afd = am.openFd(assetPath)) {
                    return afd.getLength();
                } catch (IOException e) {
                    try (InputStream in = am.open(assetPath)) {
                        return in.available();
                    } catch (IOException ex) {
                        return -1;
                    }
                }
            }

            @Override
            public InputStream open(String assetPath) throws IOException {
                return am.open(assetPath);
            }

            @Override
            public InputStream openRange(String assetPath, long start, long length) throws IOException {
                try {
                    AssetFileDescriptor afd = am.openFd(assetPath);
                    long startOffset = afd.getStartOffset() + start;
                    long avail = afd.getLength() - start;
                    if (avail < 0) {
                        afd.close();
                        throw new IOException("Range beyond EOF: " + assetPath);
                    }
                    FileInputStream fis = afd.createInputStream();
                    // createInputStream starts at afd.getStartOffset(), so skip only the requested offset inside the asset.
                    skipFully(fis, start);
                    return new ClosingFilterInputStream(fis, afd);
                } catch (IOException fdErr) {
                    InputStream in = am.open(assetPath);
                    skipFully(in, start);
                    return in;
                }
            }
        };

        QuranLocalServer.StateStore stateStore = new QuranLocalServer.StateStore() {
            @Override
            public String read() {
                return prefs.getString(STATE_KEY, "");
            }

            @Override
            public void write(String json) {
                prefs.edit().putString(STATE_KEY, json).apply();
            }
        };

        server = new QuranLocalServer(assetSource, stateStore);
        try {
            server.start();
        } catch (IOException e) {
            throw new RuntimeException("Failed to start local Quran server", e);
        }
    }

    public int getServerPort() {
        return server.getPort();
    }

    @Override
    public void onTerminate() {
        if (server != null) server.stop();
        super.onTerminate();
    }

    private static void skipFully(InputStream in, long bytes) throws IOException {
        long remaining = bytes;
        while (remaining > 0) {
            long skipped = in.skip(remaining);
            if (skipped > 0) {
                remaining -= skipped;
            } else {
                if (in.read() == -1) break;
                remaining--;
            }
        }
    }

    private static final class ClosingFilterInputStream extends InputStream {
        private final InputStream delegate;
        private final AssetFileDescriptor afd;

        ClosingFilterInputStream(InputStream delegate, AssetFileDescriptor afd) {
            this.delegate = delegate;
            this.afd = afd;
        }

        @Override
        public int read() throws IOException {
            return delegate.read();
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            return delegate.read(b, off, len);
        }

        @Override
        public void close() throws IOException {
            try {
                delegate.close();
            } finally {
                afd.close();
            }
        }
    }
}
