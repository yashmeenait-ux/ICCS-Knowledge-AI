
package com.iccs.knowledge_ai.service;

import com.iccs.knowledge_ai.dto.NavigationMenu.MainMenu;
import com.iccs.knowledge_ai.dto.NavigationMenu.SubMenu;
import com.iccs.knowledge_ai.dto.NavigationMenu.QuickQuestion;

import org.springframework.stereotype.Service;

import java.util.List;

@Service
public class PredefinedMenuService {

    // ==========================================
    // PREDEFINED CLIENT MENUS
    // ==========================================

    private final List<MainMenu> menus = List.of(

            // ==================================
            // 1. LEAVE
            // ==================================

            new MainMenu(
                    "leave",
                    "Leave",
                    "calendar",
                    List.of(

                            submenu(
                                    "1.1",
                                    "How to apply for leave",
                                    "How do I apply for casual leave?"
                            ),

                            submenu(
                                    "1.2",
                                    "Leave types and eligibility",
                                    "How many sick leaves do I get?"
                            ),

                            submenu(
                                    "1.3",
                                    "Check my leave balance",
                                    "What is my leave balance?"
                            ),

                            submenu(
                                    "1.4",
                                    "Leave approval status",
                                    "Has my leave been approved?"
                            ),

                            submenu(
                                    "1.5",
                                    "Cancel or modify a leave",
                                    "How do I cancel an applied leave?"
                            ),

                            submenu(
                                    "1.6",
                                    "Holiday calendar",
                                    "What are the holidays this year?"
                            )
                    )
            ),

            // ==================================
            // 2. ATTENDANCE
            // ==================================

            new MainMenu(
                    "attendance",
                    "Attendance",
                    "clock",
                    List.of(

                            submenu(
                                    "2.1",
                                    "Attendance regularisation process",
                                    "How do I regularise my attendance?"
                            ),

                            submenu(
                                    "2.2",
                                    "Missed punch / forgot to punch",
                                    "I forgot to punch in. What do I do?"
                            ),

                            submenu(
                                    "2.3",
                                    "Working hours and shift rules",
                                    "What are the working hours?"
                            ),

                            submenu(
                                    "2.4",
                                    "Late coming and half-day rules",
                                    "How many late marks make a half day?"
                            ),

                            submenu(
                                    "2.5",
                                    "View my attendance summary",
                                    "Show my attendance for this month"
                            ),

                            submenu(
                                    "2.6",
                                    "Employee photo for biometric",
                                    "How do I upload my photo for biometric?"
                            )
                    )
            ),

            // ==================================
            // 3. PAYROLL & DOCUMENTS
            // ==================================

            new MainMenu(
                    "payroll-documents",
                    "Payroll & Documents",
                    "wallet",
                    List.of(

                            submenu(
                                    "3.1",
                                    "Download salary slips",
                                    "How do I download my salary slip?"
                            ),

                            submenu(
                                    "3.2",
                                    "View salary structure",
                                    "Where can I see my salary structure?"
                            ),

                            submenu(
                                    "3.3",
                                    "Tax documents",
                                    "How do I download my Form 16?"
                            ),

                            submenu(
                                    "3.4",
                                    "PF & UAN Details",
                                    "How do I check my PF/ UAN details?"
                            ),

                            submenu(
                                    "3.5",
                                    "View appointment letter",
                                    "Where is my appointment letter?"
                            ),

                            submenu(
                                    "3.6",
                                    "Letters issued (appraisal, promotion, etc.)",
                                    "Where can I see my appraisal letter?"
                            )
                    )
            ),

            // ==================================
            // 4. HR POLICIES
            // ==================================

            new MainMenu(
                    "hr-policies",
                    "HR Policies",
                    "book-open",
                    List.of(

                            submenu(
                                    "4.1",
                                    "IJP Policy",
                                    "What is the IJP policy?"
                            ),

                            submenu(
                                    "4.2",
                                    "Notice period and resignation",
                                    "What is my notice period?"
                            ),

                            submenu(
                                    "4.3",
                                    "Refferal Policy",
                                    "What is the refferral policy?"
                            ),

                            submenu(
                                    "4.4",
                                    "Other policies (search by keyword)",
                                    "What is the travel policy?"
                            )
                    )
            ),

            // ==================================
            // 5. MANAGER CORNER
            // ==================================

            new MainMenu(
                    "manager-corner",
                    "Manager Corner",
                    "users",
                    List.of(

                            submenu(
                                    "5.1",
                                    "Approve leaves of my team",
                                    "How do I approve my team's leave?"
                            ),

                            submenu(
                                    "5.2",
                                    "View attendance of my team",
                                    "How do I see my team's attendance?"
                            ),

                            submenu(
                                    "5.3",
                                    "Raise a requisition in HRMS",
                                    "How do I raise a hiring requisition?"
                            )
                    )
            ),

            // ==================================
            // 6. RAISE A COMPLAINT
            // ==================================

            new MainMenu(
                    "raise-complaint",
                    "Raise a Complaint",
                    "message-square-warning",
                    List.of(

                            submenu(
                                    "6.1",
                                    "Harassment (serious)",
                                    "I want to report harassment"
                            ),

                            submenu(
                                    "6.2",
                                    "Discrimination (serious)",
                                    "I want to report discrimination"
                            ),

                            submenu(
                                    "6.3",
                                    "Workplace safety (serious)",
                                    "I want to report a safety issue"
                            ),

                            submenu(
                                    "6.4",
                                    "Manager or colleague conduct",
                                    "I have an issue with my manager"
                            ),

                            submenu(
                                    "6.5",
                                    "Pay or policy-related grievance",
                                    "My salary is incorrect"
                            ),

                            submenu(
                                    "6.6",
                                    "Other grievance",
                                    "I want to raise a complaint"
                            )
                    )
            ),

            // ==================================
            // 7. TRACK MY COMPLAINT
            // ==================================

            new MainMenu(
                    "track-complaint",
                    "Track My Complaint",
                    "clipboard-list",
                    List.of(

                            submenu(
                                    "7.1",
                                    "Check ticket status by ticket ID",
                                    "What is the status of my complaint?"
                            ),

                            submenu(
                                    "7.2",
                                    "View my recent complaints",
                                    "Show my recent complaints"
                            )
                    )
            ),

            // ==================================
            // 8. TALK TO ER
            // ==================================

            new MainMenu(
                    "talk-to-er",
                    "Talk to ER",
                    "headset",
                    List.of(

                            submenu(
                                    "8.1",
                                    "ER contact details and working hours",
                                    "Who do I contact in HR?"
                            )
                    )
            )
    );

    // ==========================================
    // CREATE SUBMENU AND QUICK QUESTION
    // ==========================================

    private static SubMenu submenu(
            String id,
            String title,
            String question
    ) {

        return new SubMenu(
                id,
                title,
                List.of(
                        new QuickQuestion(
                                id + "-q1",
                                question,
                                question
                        )
                )
        );
    }

    // ==========================================
    // GET PUBLIC CHATBOT MENUS
    // ==========================================

    public List<MainMenu> getAllMenus() {

        return menus.stream()
                .filter(menu ->
                        !"manager-corner".equals(menu.id())
                )
                .toList();
    }

    // ==========================================
    // GET PUBLIC MAIN MENU BY ID
    // ==========================================

    public MainMenu getMenuById(String menuId) {

        return getAllMenus()
                .stream()
                .filter(menu ->
                        menu.id().equals(menuId)
                )
                .findFirst()
                .orElse(null);
    }

    // ==========================================
    // GET PUBLIC SUBMENU BY ID
    // ==========================================

    public SubMenu getSubMenuById(
            String menuId,
            String subMenuId
    ) {

        MainMenu menu = getMenuById(menuId);

        if (menu == null) {

            return null;
        }

        return menu.subMenus()
                .stream()
                .filter(subMenu ->
                        subMenu.id().equals(subMenuId)
                )
                .findFirst()
                .orElse(null);
    }

    // ==========================================
    // CHECK HRMS LOOKUP REQUIREMENT
    // ==========================================

    public boolean requiresHrmsLookup(String subMenuId) {

        return "1.3".equals(subMenuId)
                || "1.4".equals(subMenuId)
                || "2.5".equals(subMenuId);
    }

    // ==========================================
    // CHECK COMPLAINT CREATION REQUIREMENT
    // ==========================================

    public boolean requiresComplaintCreation(
            String subMenuId
    ) {

        return subMenuId != null
                && subMenuId.startsWith("6.");
    }

    // ==========================================
    // CHECK COMPLAINT LOOKUP REQUIREMENT
    // ==========================================

    public boolean requiresComplaintLookup(
            String subMenuId
    ) {

        return "7.1".equals(subMenuId)
                || "7.2".equals(subMenuId);
    }

    // ==========================================
    // CHECK SERIOUS COMPLAINT
    // ==========================================

    public boolean isSeriousComplaint(
            String subMenuId
    ) {

        return "6.1".equals(subMenuId)
                || "6.2".equals(subMenuId)
                || "6.3".equals(subMenuId);
    }
}
