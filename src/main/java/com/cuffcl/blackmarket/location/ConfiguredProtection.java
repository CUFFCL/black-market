package com.cuffcl.blackmarket.location;

import java.util.List;
import org.bukkit.configuration.ConfigurationSection;

/** A protection check with settings of its own in integrations.yml. */
public interface ConfiguredProtection extends ProtectionCheck {

    void configure(ConfigurationSection section);

    /** Things staff should know about, for example configured flag names that do not exist. */
    List<String> warnings();
}
