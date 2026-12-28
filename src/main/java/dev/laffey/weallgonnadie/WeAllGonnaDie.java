package dev.laffey.weallgonnadie;

import net.fabricmc.api.ModInitializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class WeAllGonnaDie implements ModInitializer {
    public static final String MOD_ID = "weallgonnadie";
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    @Override
    public void onInitialize() {
        WeAllGonnaDieConfig.reload();
        WeAllGonnaDieManager.init();
        WeAllGonnaDieCommand.register();
        LOGGER.info("WeAllGonnaDie initialized");
    }
}
