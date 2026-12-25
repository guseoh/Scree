package io.github.guseoh.scree.server.stream;

import io.github.guseoh.scree.server.http.CaptureIdValidator;
import io.github.guseoh.scree.server.http.LoopbackOriginValidator;
import jakarta.websocket.CloseReason;
import jakarta.websocket.Endpoint;
import jakarta.websocket.EndpointConfig;
import jakarta.websocket.MessageHandler;
import jakarta.websocket.Session;
import jakarta.websocket.server.ServerEndpointConfig;

/** Programmatic Jakarta WebSocket endpoint mapped to /ws/captures/{captureId}/live. */
public final class LiveCaptureWebSocketEndpoint extends Endpoint {
    public static final String HUB_PROPERTY = "scree.liveStreamHub";
    public static final String PATH = "/ws/captures/{captureId}/live";

    /** Rejects cross-origin browser WebSocket handshakes (CSWSH) while allowing loopback and non-browser clients. */
    public static final class LoopbackConfigurator extends ServerEndpointConfig.Configurator {
        @Override
        public boolean checkOrigin(String originHeaderValue) {
            return LoopbackOriginValidator.isAllowedOrigin(originHeaderValue);
        }
    }

    @Override
    public void onOpen(Session session, EndpointConfig config) {
        LiveStreamHub hub = (LiveStreamHub) config.getUserProperties().get(HUB_PROPERTY);
        String captureId = session.getPathParameters().get("captureId");
        if (hub == null || !CaptureIdValidator.isValid(captureId)) {
            try {
                session.close(new CloseReason(CloseReason.CloseCodes.CANNOT_ACCEPT, "Invalid captureId"));
            } catch (Exception ignored) {
                // Best-effort close.
            }
            return;
        }
        session.getUserProperties().put(HUB_PROPERTY, hub);
        hub.register(captureId, session);
        session.addMessageHandler(String.class, (MessageHandler.Whole<String>) message ->
                hub.handleClientMessage(captureId, session, message));
    }

    @Override
    public void onClose(Session session, CloseReason closeReason) {
        LiveStreamHub hub = (LiveStreamHub) session.getUserProperties().get(HUB_PROPERTY);
        String captureId = session.getPathParameters().get("captureId");
        if (hub != null && captureId != null) {
            hub.unregister(captureId, session);
        }
    }

    @Override
    public void onError(Session session, Throwable thr) {
        LiveStreamHub hub = (LiveStreamHub) session.getUserProperties().get(HUB_PROPERTY);
        String captureId = session.getPathParameters().get("captureId");
        if (hub != null && captureId != null) {
            hub.unregister(captureId, session);
        }
    }
}
