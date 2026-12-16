package dev.example.userplush;

import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents;
import org.bukkit.plugin.java.JavaPlugin;

public final class UserplushPlugin extends JavaPlugin {

    @Override
    public void onEnable() {
        MannequinItems items = new MannequinItems(this);
        getServer().getPluginManager().registerEvents(new MannequinListener(this, items), this);

        // Brigadier コマンド(plugin.yml への commands 記述は不要)
        getLifecycleManager().registerEventHandler(LifecycleEvents.COMMANDS, event ->
                event.registrar().register(MannequinCommand.build(items, this), "ミニマネキンを入手"));
    }
}
