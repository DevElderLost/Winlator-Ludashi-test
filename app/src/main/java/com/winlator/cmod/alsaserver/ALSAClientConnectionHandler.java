package com.winlator.cmod.alsaserver;

import com.winlator.cmod.xconnector.ConnectedClient;
import com.winlator.cmod.xconnector.ConnectionHandler;

public class ALSAClientConnectionHandler implements ConnectionHandler {
    @Override
    public void handleNewConnection(ConnectedClient client) {
        client.setTag(new ALSAClient());
    }

    @Override
    public void handleConnectionShutdown(ConnectedClient client) {
        ((ALSAClient)client.getTag()).release();
    }
}
