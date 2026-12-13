package com.mckenziejdan.slackminecraft;

import org.bukkit.plugin.PluginDescriptionFile;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PluginMetadataTest {
    @Test void packagedDescriptorDeclaresCommandPermissionAndVersion() throws Exception {
        try (var input = getClass().getResourceAsStream("/plugin.yml")) {
            assertNotNull(input);
            var description = new PluginDescriptionFile(input);
            assertTrue(description.getCommands().containsKey("slackminecraft"));
            // No command-level permission: each sub-command checks its own, so players can use link and unlink.
            assertFalse(description.getCommands().get("slackminecraft").containsKey("permission"));
            var permissions = description.getPermissions().stream().collect(java.util.stream.Collectors.toMap(
                    org.bukkit.permissions.Permission::getName, org.bukkit.permissions.Permission::getDefault));
            assertEquals(org.bukkit.permissions.PermissionDefault.OP, permissions.get("slackminecraft.admin"));
            assertEquals(org.bukkit.permissions.PermissionDefault.TRUE, permissions.get("slackminecraft.link"));
            // The oldest server that loads the plugin. The build uses a newer API.
            assertEquals("26.2", description.getAPIVersion());
            assertFalse(description.getVersion().contains("${"));
        }
    }
}
