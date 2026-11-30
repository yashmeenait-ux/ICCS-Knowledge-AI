
(() => {

    "use strict";

    // ==========================================
    // DOM ELEMENTS
    // ==========================================

    const form = document.getElementById(
        "agentConfigForm"
    );

    const fields = document.getElementById(
        "agentConfigFields"
    );

    const saveBtn = document.getElementById(
        "saveAgentBtn"
    );

    const reloadBtn = document.getElementById(
        "reloadAgentBtn"
    );

    const status = document.getElementById(
        "agentConfigStatus"
    );

    if (!form || !fields || !saveBtn || !reloadBtn) {
        return;
    }

    const controls = {

        name: document.getElementById("agentName"),

        description: document.getElementById(
            "agentDescription"
        ),

        welcome: document.getElementById(
            "agentWelcome"
        ),

        tone: document.getElementById("agentTone"),

        language: document.getElementById(
            "agentLanguage"
        ),

        instructions: document.getElementById(
            "agentInstructions"
        ),

        fallback: document.getElementById(
            "agentFallback"
        )
    };

    const API_URL = "/api/agent/configuration";

    let loading = false;

    let saving = false;

    let loaded = false;

    let savedSettings = null;

    // ==========================================
    // STATUS MESSAGE
    // ==========================================

    function showStatus(message, type = "info") {

        if (!status) return;

        status.textContent = message;

        status.dataset.status = type;

        status.classList.toggle(
            "error-message",
            type === "error"
        );

        status.classList.toggle(
            "success-message",
            type === "success"
        );
    }

    // ==========================================
    // CONTROL STATES
    // ==========================================

    function updateControls() {

        fields.disabled =
            loading || saving || !loaded;

        reloadBtn.disabled =
            loading || saving;

        saveBtn.disabled =
            loading || saving || !loaded;

        saveBtn.textContent = saving

            ? "Saving Configuration..."

            : "Save Agent Configuration";

        reloadBtn.textContent = loading

            ? "Loading..."

            : "Reload Settings";
    }

    // ==========================================
    // READ API RESPONSE
    // ==========================================

    async function readResponse(response) {

        let data;

        try {

            data = await response.json();

        } catch {

            throw new Error(
                `Unable to read server response (HTTP ${response.status}).`
            );
        }

        if (!response.ok) {

            throw new Error(

                data?.message ||

                data?.detail ||

                `Request failed (HTTP ${response.status}).`
            );
        }

        return data;
    }

    // ==========================================
    // VALIDATE SERVER CONFIGURATION
    // ==========================================

    function validateResponse(data) {

        if (!data || typeof data !== "object") {

            throw new Error(
                "Invalid agent configuration response."
            );
        }

        for (const key of Object.keys(controls)) {

            if (typeof data[key] !== "string") {

                throw new Error(
                    `Invalid configuration field: ${key}`
                );
            }
        }

        return data;
    }

    // ==========================================
    // POPULATE FORM
    // ==========================================

    function populateForm(settings) {

        validateResponse(settings);

        for (const [key, control] of
            Object.entries(controls)) {

            if (!control) continue;

            const value = settings[key] ?? "";

            // Preserve previously saved custom
            // tone or language values.

            if (control.tagName === "SELECT") {

                const exists = Array.from(
                    control.options
                ).some(option => option.value === value);

                if (!exists && value) {

                    const option =
                        document.createElement("option");

                    option.value = value;

                    option.textContent = value;

                    control.appendChild(option);
                }
            }

            control.value = value;
        }

        savedSettings = readForm();
    }

    // ==========================================
    // READ FORM VALUES
    // ==========================================

    function readForm() {

        return {

            name:
                controls.name?.value.trim() || "",

            description:
                controls.description?.value.trim() || "",

            welcome:
                controls.welcome?.value.trim() || "",

            instructions:
                controls.instructions?.value.trim() || "",

            tone:
                controls.tone?.value.trim() || "",

            language:
                controls.language?.value.trim() || "",

            fallback:
                controls.fallback?.value.trim() || ""
        };
    }

    // ==========================================
    // UNSAVED CHANGES
    // ==========================================

    function hasUnsavedChanges() {

        if (!savedSettings) return false;

        return JSON.stringify(readForm()) !==
            JSON.stringify(savedSettings);
    }

    // ==========================================
    // VALIDATE CONFIGURATION
    // ==========================================

    function validateSettings(settings) {

        const rules = [

            ["name", "Agent name", 100, true],

            ["description", "Agent description", 500, true],

            ["welcome", "Welcome message", 2000, true],

            ["instructions", "Additional instructions", 4000, false],

            ["tone", "Response tone", 100, true],

            ["language", "Response language", 100, true],

            ["fallback", "Fallback message", 1000, true]
        ];

        for (const [key, label, max, required] of rules) {

            const value = settings[key];

            if (required && !value) {

                controls[key]?.focus();

                throw new Error(
                    `${label} is required.`
                );
            }

            if (value.length > max) {

                controls[key]?.focus();

                throw new Error(
                    `${label} cannot exceed ${max} characters.`
                );
            }
        }
    }

    // ==========================================
    // LOAD AGENT CONFIGURATION
    // ==========================================

    async function loadConfiguration() {

        if (loading || saving) return;

        loading = true;

        updateControls();

        showStatus(
            "Loading agent configuration...",
            "info"
        );

        try {

            const response = await fetch(

                API_URL,

                {
                    method: "GET",

                    cache: "no-store",

                    headers: {
                        "Accept": "application/json"
                    }
                }
            );

            const settings =
                await readResponse(response);

            populateForm(settings);

            loaded = true;

            showStatus(
                "Agent configuration loaded successfully.",
                "success"
            );

        } catch (error) {

            console.error(
                "Agent configuration loading failed:",
                error
            );

            showStatus(

                error.message ||
                "Unable to load agent configuration.",

                "error"
            );

        } finally {

            loading = false;

            updateControls();
        }
    }

    // ==========================================
    // SAVE AGENT CONFIGURATION
    // ==========================================

    async function saveConfiguration(event) {

        event.preventDefault();

        if (saving || loading || !loaded) return;

        const settings = readForm();

        try {

            validateSettings(settings);

        } catch (error) {

            showStatus(error.message, "error");

            return;
        }

        if (!hasUnsavedChanges()) {

            showStatus(
                "No configuration changes to save.",
                "info"
            );

            return;
        }

        saving = true;

        updateControls();

        showStatus(
            "Saving agent configuration...",
            "info"
        );

        try {

            const response = await fetch(

                API_URL,

                {
                    method: "PUT",

                    headers: {

                        "Content-Type": "application/json",

                        "Accept": "application/json"
                    },

                    body: JSON.stringify(settings)
                }
            );

            const updatedSettings =
                await readResponse(response);

            populateForm(updatedSettings);

            showStatus(

                "Agent configuration saved successfully. "
                + "Updated settings will be used in subsequent conversations.",

                "success"
            );

        } catch (error) {

            console.error(
                "Agent configuration save failed:",
                error
            );

            showStatus(

                error.message ||
                "Unable to save agent configuration.",

                "error"
            );

        } finally {

            saving = false;

            updateControls();
        }
    }

    // ==========================================
    // RELOAD SAVED CONFIGURATION
    // ==========================================

    reloadBtn.addEventListener("click", () => {

        if (loading || saving) return;

        if (hasUnsavedChanges()) {

            const proceed = window.confirm(

                "You have unsaved changes. "
                + "Reloading will discard these changes. Continue?"
            );

            if (!proceed) return;
        }

        loadConfiguration();
    });

    // ==========================================
    // TRACK FORM CHANGES
    // ==========================================

    form.addEventListener("input", () => {

        if (!loaded || loading || saving) return;

        if (hasUnsavedChanges()) {

            showStatus(
                "You have unsaved configuration changes.",
                "info"
            );

        } else {

            showStatus(
                "Configuration is up to date.",
                "success"
            );
        }
    });

    // ==========================================
    // SAVE EVENT
    // ==========================================

    form.addEventListener(
        "submit",
        saveConfiguration
    );

    // ==========================================
    // INITIALIZATION
    // ==========================================

    updateControls();

    loadConfiguration();

})();
