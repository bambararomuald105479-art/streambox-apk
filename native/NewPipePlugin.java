package com.streambox.app;

import android.app.DownloadManager;
import android.content.Context;
import android.net.Uri;
import android.os.Environment;

import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

import org.schabi.newpipe.extractor.NewPipe;
import org.schabi.newpipe.extractor.downloader.Downloader;
import org.schabi.newpipe.extractor.downloader.Request;
import org.schabi.newpipe.extractor.downloader.Response;
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException;
import org.schabi.newpipe.extractor.stream.AudioStream;
import org.schabi.newpipe.extractor.stream.StreamInfo;
import org.schabi.newpipe.extractor.stream.VideoStream;

import java.io.IOException;
import java.util.List;
import java.util.Map;

import okhttp3.OkHttpClient;
import okhttp3.RequestBody;

@CapacitorPlugin(name = "NewPipe")
public class NewPipePlugin extends Plugin {
    private static boolean initialized = false;
    private static final OkHttpClient client = new OkHttpClient();

    private static synchronized void ensureInit() {
        if (initialized) return;
        NewPipe.init(new Downloader() {
            @Override
            public Response execute(Request request) throws IOException, ReCaptchaException {
                okhttp3.Request.Builder builder = new okhttp3.Request.Builder().url(request.url());
                for (Map.Entry<String, List<String>> entry : request.headers().entrySet()) {
                    for (String val : entry.getValue()) {
                        builder.addHeader(entry.getKey(), val);
                    }
                }
                if ("POST".equalsIgnoreCase(request.httpMethod())) {
                    byte[] data = request.dataToSend() != null ? request.dataToSend() : new byte[0];
                    builder.post(RequestBody.create(data));
                } else {
                    builder.get();
                }
                try (okhttp3.Response res = client.newCall(builder.build()).execute()) {
                    String body = res.body() != null ? res.body().string() : "";
                    return new Response(res.code(), res.message(), res.headers().toMultimap(), body, res.request().url().toString());
                }
            }
        });
        initialized = true;
    }

    @PluginMethod
    public void getStreams(PluginCall call) {
        String url = call.getString("url", "");
        if (url.isEmpty()) {
            call.reject("URL manquante");
            return;
        }
        new Thread(() -> {
            try {
                ensureInit();
                StreamInfo info = StreamInfo.getInfo(url);
                JSObject ret = new JSObject();
                JSArray formats = new JSArray();
                String bestVideo = "";
                for (VideoStream vs : info.getVideoStreams()) {
                    if (vs.getContent() != null && !vs.getContent().isEmpty()) {
                        if (bestVideo.isEmpty() || "720p".equals(vs.getResolution()) || "360p".equals(vs.getResolution())) {
                            bestVideo = vs.getContent();
                        }
                        JSObject f = new JSObject();
                        f.put("quality", vs.getResolution() != null ? vs.getResolution() : "MP4");
                        f.put("ext", vs.getFormat() != null ? vs.getFormat().getSuffix() : "mp4");
                        f.put("url", vs.getContent());
                        formats.put(f);
                    }
                }
                if (bestVideo.isEmpty() && info.getHlsUrl() != null && !info.getHlsUrl().isEmpty()) {
                    bestVideo = info.getHlsUrl();
                }
                if (bestVideo.isEmpty()) {
                    for (VideoStream vs : info.getVideoOnlyStreams()) {
                        if (vs.getContent() != null && !vs.getContent().isEmpty()) {
                            if (bestVideo.isEmpty() || "720p".equals(vs.getResolution())) {
                                bestVideo = vs.getContent();
                            }
                            JSObject f = new JSObject();
                            f.put("quality", (vs.getResolution() != null ? vs.getResolution() : "HD") + " (no-audio)");
                            f.put("ext", vs.getFormat() != null ? vs.getFormat().getSuffix() : "mp4");
                            f.put("url", vs.getContent());
                            formats.put(f);
                        }
                    }
                }
                String bestAudio = "";
                for (AudioStream as : info.getAudioStreams()) {
                    if (as.getContent() != null && !as.getContent().isEmpty()) {
                        bestAudio = as.getContent();
                        break;
                    }
                }
                if (bestVideo.isEmpty() && bestAudio.isEmpty()) {
                    call.reject("0 flux (muxed=" + info.getVideoStreams().size() + ", videoOnly=" + info.getVideoOnlyStreams().size() + ", audio=" + info.getAudioStreams().size() + ")");
                    return;
                }
                ret.put("direct_url", bestVideo);
                ret.put("audio_url", bestAudio);
                ret.put("formats", formats);
                call.resolve(ret);
            } catch (Exception e) {
                call.reject("Erreur NewPipe: " + e.getMessage());
            }
        }).start();
    }

    @PluginMethod
    public void download(PluginCall call) {
        String url = call.getString("url", "");
        String filename = call.getString("filename", "streambox_video.mp4");
        if (url.isEmpty()) {
            call.reject("URL manquante");
            return;
        }
        new Thread(() -> {
            try {
                java.io.File dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
                if (!dir.exists()) dir.mkdirs();
                java.io.File outFile = new java.io.File(dir, filename);
                okhttp3.Request req = new okhttp3.Request.Builder()
                        .url(url)
                        .header("User-Agent", "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36")
                        .build();
                try (okhttp3.Response res = client.newCall(req).execute()) {
                    if (!res.isSuccessful() || res.body() == null) {
                        call.reject("HTTP " + res.code());
                        return;
                    }
                    try (java.io.InputStream is = res.body().byteStream();
                         java.io.FileOutputStream fos = new java.io.FileOutputStream(outFile)) {
                        byte[] buf = new byte[8192];
                        int len;
                        while ((len = is.read(buf)) != -1) {
                            fos.write(buf, 0, len);
                        }
                    }
                }
                JSObject ret = new JSObject();
                ret.put("started", true);
                ret.put("path", outFile.getAbsolutePath());
                call.resolve(ret);
            } catch (Exception e) {
                call.reject("Erreur téléchargement: " + e.getMessage());
            }
        }).start();
    }
}
