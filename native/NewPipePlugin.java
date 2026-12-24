package com.streambox.app;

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
                    if (!vs.isVideoOnly() && vs.getContent() != null && !vs.getContent().isEmpty()) {
                        if (bestVideo.isEmpty() || "720p".equals(vs.getResolution())) {
                            bestVideo = vs.getContent();
                        }
                        JSObject f = new JSObject();
                        f.put("quality", vs.getResolution());
                        f.put("ext", vs.getFormat() != null ? vs.getFormat().getSuffix() : "mp4");
                        f.put("url", vs.getContent());
                        formats.put(f);
                    }
                }
                String bestAudio = "";
                for (AudioStream as : info.getAudioStreams()) {
                    if (as.getContent() != null && !as.getContent().isEmpty()) {
                        bestAudio = as.getContent();
                        break;
                    }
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
}
