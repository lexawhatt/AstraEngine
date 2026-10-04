package dev.lexawhatt.astraengine.verification;

import dev.lexawhatt.astraengine.client.render.CosmosRenderer;
import java.lang.reflect.Field;

/** Keeps retained direct/nominal-prepass diagnostics independent of the new production endpoint path. */
final class EndpointCloudScope implements AutoCloseable {
    private final Object owner;
    private final Field transport;
    private final Object original;

    EndpointCloudScope(CosmosRenderer renderer) throws ReflectiveOperationException {
        Field pass = CosmosRenderer.class.getDeclaredField("endpointClouds"); pass.setAccessible(true);
        owner = pass.get(renderer);
        transport = owner.getClass().getDeclaredField("transport"); transport.setAccessible(true);
        original = transport.get(owner);
        transport.set(owner, null);
    }

    @Override public void close() throws ReflectiveOperationException { transport.set(owner, original); }
}
