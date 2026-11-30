
package com.iccs.knowledge_ai.controller;

import com.iccs.knowledge_ai.dto.NavigationMenu.MainMenu;
import com.iccs.knowledge_ai.dto.NavigationMenu.SubMenu;

import com.iccs.knowledge_ai.service.PredefinedMenuService;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/navigation")
public class KnowledgeNavigationController {

    private final PredefinedMenuService predefinedMenuService;

    public KnowledgeNavigationController(
            PredefinedMenuService predefinedMenuService
    ) {

        this.predefinedMenuService = predefinedMenuService;
    }

    // ==========================================
    // GET ALL PREDEFINED MAIN MENUS
    // ==========================================

    @GetMapping
    public List<MainMenu> getAllMenus() {

        return predefinedMenuService.getAllMenus();
    }

    // ==========================================
    // GET A SPECIFIC MAIN MENU
    // ==========================================

    @GetMapping("/menu/{menuId}")
    public MainMenu getMenu(
            @PathVariable String menuId
    ) {

        MainMenu menu =
                predefinedMenuService.getMenuById(menuId);

        if (menu == null) {

            throw new ResponseStatusException(
                    HttpStatus.NOT_FOUND,
                    "Menu not found"
            );
        }

        return menu;
    }

    // ==========================================
    // GET A SPECIFIC SUBMENU
    // ==========================================

    @GetMapping("/menu/{menuId}/submenu/{subMenuId}")
    public SubMenu getSubMenu(

            @PathVariable String menuId,

            @PathVariable String subMenuId
    ) {

        SubMenu subMenu =
                predefinedMenuService.getSubMenuById(
                        menuId,
                        subMenuId
                );

        if (subMenu == null) {

            throw new ResponseStatusException(
                    HttpStatus.NOT_FOUND,
                    "Submenu not found"
            );
        }

        return subMenu;
    }

    // ==========================================
    // LEGACY DOCUMENT NAVIGATION - DISABLED
    // ==========================================

    @GetMapping("/{sourceId}")
    public Map<String, Object> getLegacyMenu(
            @PathVariable Long sourceId
    ) {

        throw new ResponseStatusException(
                HttpStatus.GONE,
                "Document-based navigation has been removed"
        );
    }

    // ==========================================
    // LEGACY GENERATION STATUS
    // ==========================================

    @GetMapping("/status")
    public List<Map<String, Object>> getStatuses() {

        return List.of();
    }

    // ==========================================
    // AUTOMATIC GENERATION - DISABLED
    // ==========================================

    @PostMapping("/generate/{sourceId}")
    public Map<String, Object> generate(
            @PathVariable Long sourceId
    ) {

        throw new ResponseStatusException(
                HttpStatus.GONE,
                "Automatic menu generation has been removed"
        );
    }

    // ==========================================
    // MISSING MENU GENERATION - DISABLED
    // ==========================================

    @PostMapping("/generate-missing")
    public Map<String, Object> generateMissingMenus() {

        throw new ResponseStatusException(
                HttpStatus.GONE,
                "Automatic menu generation has been removed"
        );
    }
}
