package dev.laffey.weallgonnadie.dev;

import net.fabricmc.api.ModInitializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class WeAllGonnaDieDev implements ModInitializer {
    public static final String MOD_ID = "weallgonnadie-dev";
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    @Override
    public void onInitialize() {
        FakeBotManager.init();
        BotCommand.register();
        LOGGER.info("WeAllGonnaDie dev bots enabled");
    }
}
