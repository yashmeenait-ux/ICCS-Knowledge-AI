
const uploadForm = document.getElementById("uploadForm");
const uploadBtn = document.getElementById("uploadBtn");
const uploadStatus = document.getElementById("uploadStatus");

const knowledgeTable =
    document.getElementById("knowledgeTable");

const refreshBtn =
    document.getElementById("refreshBtn");

let loadingKnowledge = false;
let uploading = false;

// ==========================================
// STATUS MESSAGE
// ==========================================

function setStatus(message, type = "info") {

    if (!uploadStatus) return;

    uploadStatus.textContent = message;
    uploadStatus.dataset.status = type;
}

// ==========================================
// UPDATE STATISTICS
// ==========================================

function setStat(id, value) {

    const node = document.getElementById(id);

    if (node) {
        node.textContent = value;
    }
}

// ==========================================
// CREATE TABLE CELL
// ==========================================

function createCell(value) {

    const cell = document.createElement("td");

    cell.textContent = value ?? "";

    return cell;
}

// ==========================================
// GET TABLE BODY
// ==========================================

function getKnowledgeTableBody() {

    if (!knowledgeTable) return null;

    return knowledgeTable.tagName === "TABLE"

        ? knowledgeTable.tBodies[0]
            || knowledgeTable.createTBody()

        : knowledgeTable;
}

// ==========================================
// TABLE MESSAGE
// ==========================================

function showTableMessage(message) {

    const tableBody = getKnowledgeTableBody();

    if (!tableBody) return;

    const row = document.createElement("tr");

    const cell = createCell(message);

    cell.colSpan = 5;

    row.appendChild(cell);

    tableBody.replaceChildren(row);
}

// ==========================================
// LOAD KNOWLEDGE SOURCES
// ==========================================

async function loadKnowledge() {

    if (loadingKnowledge) return;

    loadingKnowledge = true;

    if (refreshBtn) {
        refreshBtn.disabled = true;
    }

    try {

        const response = await fetch(
            "/api/knowledge",
            {
                cache: "no-store"
            }
        );

        if (!response.ok) {

            throw new Error(
                "Unable to load knowledge sources"
            );
        }

        const sources = await response.json();

        if (!Array.isArray(sources)) {

            throw new Error(
                "Invalid knowledge source response"
            );
        }

        setStat(
            "totalSources",
            sources.length
        );

        setStat(
            "readySources",

            sources.filter(
                source => source.status === "READY"
            ).length
        );

        setStat(
            "totalChunks",

            sources.reduce(
                (sum, source) =>
                    sum + (Number(source.chunkCount) || 0),
                0
            )
        );

        renderKnowledge(sources);

    } catch (error) {

        console.error(
            "Knowledge loading failed:",
            error
        );

        showTableMessage(
            "Unable to load knowledge sources. Please refresh."
        );

    } finally {

        loadingKnowledge = false;

        if (refreshBtn) {
            refreshBtn.disabled = false;
        }
    }
}

// ==========================================
// RENDER KNOWLEDGE SOURCES
// ==========================================

function renderKnowledge(sources) {

    const tableBody = getKnowledgeTableBody();

    if (!tableBody) return;

    tableBody.replaceChildren();

    if (!sources.length) {

        showTableMessage(
            "No knowledge sources uploaded yet."
        );

        return;
    }

    sources.forEach(source => {

        const row = document.createElement("tr");

        const title = createCell(
            source.title
        );

        const file = createCell(
            source.fileName
        );

        const status = createCell(
            source.status
        );

        const chunks = createCell(
            source.chunkCount ?? 0
        );

        // ==================================
        // ACTION BUTTONS
        // ==================================

        const actions = document.createElement("td");

        const actionGroup =
            document.createElement("div");

        actionGroup.className =
            "knowledge-table-actions";

        const remove =
            document.createElement("button");

        remove.type = "button";

        remove.className = "delete-btn";

        remove.textContent = "Delete";

        remove.onclick = () =>
            deleteKnowledge(
                source.id,
                source.title,
                remove
            );

        actionGroup.appendChild(remove);

        actions.appendChild(actionGroup);

        row.append(
            title,
            file,
            status,
            chunks,
            actions
        );

        tableBody.appendChild(row);
    });
}

// ==========================================
// DELETE KNOWLEDGE
// ==========================================

const deletingSources = new Set();

async function deleteKnowledge(id, title, button) {

    if (deletingSources.has(id)) return;

    if (!confirm(`Delete "${title}"?`)) {
        return;
    }

    deletingSources.add(id);

    if (button) {

        button.disabled = true;
        button.textContent = "Deleting...";
    }

    try {

        const response = await fetch(

            `/api/knowledge/${encodeURIComponent(id)}`,

            {
                method: "DELETE"
            }
        );

        if (!response.ok) {

            throw new Error(
                "Unable to delete knowledge"
            );
        }

        setStatus(
            "Knowledge source deleted successfully.",
            "success"
        );

        await loadKnowledge();

    } catch (error) {

        console.error(
            "Knowledge deletion failed:",
            error
        );

        setStatus(
            error.message || "Deletion failed.",
            "error"
        );

    } finally {

        deletingSources.delete(id);

        if (button) {

            button.disabled = false;
            button.textContent = "Delete";
        }
    }
}

// ==========================================
// UPLOAD KNOWLEDGE
// ==========================================

if (uploadForm && uploadBtn) {

    uploadForm.addEventListener(

        "submit",

        async event => {

            event.preventDefault();

            if (uploading) return;

            const formData =
                new FormData(uploadForm);

            const file =
                formData.get("file");

            // ==============================
            // FILE VALIDATION
            // ==============================

            if (!(file instanceof File) || !file.size) {

                setStatus(
                    "Please select a knowledge file.",
                    "error"
                );

                return;
            }

            if (!file.name.toLowerCase().endsWith(".pdf")) {

                setStatus(
                    "Currently, only PDF uploads are supported.",
                    "error"
                );

                return;
            }

            if (file.size > 25 * 1024 * 1024) {

                setStatus(
                    "Maximum file size is 25 MB.",
                    "error"
                );

                return;
            }

            uploading = true;

            uploadBtn.disabled = true;

            const originalLabel =
                uploadBtn.textContent;

            uploadBtn.textContent =
                "Processing...";

            setStatus(
                "Uploading and processing knowledge...",
                "info"
            );

            try {

                const response = await fetch(

                    "/api/knowledge/upload",

                    {
                        method: "POST",
                        body: formData
                    }
                );

                let data;

                try {

                    data = await response.json();

                } catch {

                    throw new Error(
                        `Unable to read server response (HTTP ${response.status}).`
                    );
                }

                if (!response.ok || !data?.success) {

                    throw new Error(
                        data?.message || "Upload failed"
                    );
                }

                uploadForm.reset();

                setStatus(

                    "Knowledge uploaded successfully. "
                    + "The document is available for AI-powered questions after indexing is complete.",

                    "success"
                );

                await loadKnowledge();

            } catch (error) {

                console.error(
                    "Knowledge upload failed:",
                    error
                );

                setStatus(
                    error.message || "Upload failed.",
                    "error"
                );

            } finally {

                uploading = false;

                uploadBtn.disabled = false;

                uploadBtn.textContent =
                    originalLabel;
            }
        }
    );
}

// ==========================================
// MANUAL REFRESH
// ==========================================

if (refreshBtn) {

    refreshBtn.addEventListener(
        "click",
        loadKnowledge
    );
}

// ==========================================
// INITIAL LOAD
// ==========================================

loadKnowledge();

// ==========================================
// KNOWLEDGE STATUS REFRESH
// ==========================================

setInterval(() => {

    if (!document.hidden && !uploading
        && deletingSources.size === 0) {

        loadKnowledge();
    }

}, 5000);
