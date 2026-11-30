
package com.iccs.knowledge_ai.service;

import org.springframework.stereotype.Service;

@Service
public class NavigationBackgroundService {

    // Automatic menu generation is disabled.
    // Predefined menus will replace AI-generated navigation.

    public void generateAsync(Long sourceId) {

        // Automatic generation removed.
    }

    // Scheduled menu recovery is disabled.

    public void recoverMissingMenus() {

        // Automatic recovery removed.
    }

    // Automatic menu generation status.

    public String getStatus(Long sourceId) {

        return "DISABLED";
    }

    // Background generation state is no longer maintained.

    public void clearState(Long sourceId) {

        // No background state to clear.
    }
}
