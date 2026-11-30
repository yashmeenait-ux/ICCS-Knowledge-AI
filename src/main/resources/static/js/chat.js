const messages = document.getElementById("messages");
const form = document.getElementById("chatForm");
const input = document.getElementById("question");
const sendBtn = document.getElementById("sendBtn");
const newChat = document.getElementById("newChat");
const welcomeHTML = messages.innerHTML;
const MAX_HISTORY = 12;
const REQUEST_TIMEOUT_MS = 90000;
let agentProfile = {
    name: "ICCS Knowledge AI",
    description: "Enterprise knowledge at your fingertips",
    welcome: "Select a menu or ask your question directly."
};
let profileSequence = 0;

function applyAgentProfile() {
    const fields = {
        agentName: agentProfile.name,
        agentDescription: agentProfile.description,
        welcomeMessage: agentProfile.welcome
    };
    for (const [id, value] of Object.entries(fields)) {
        const node = document.getElementById(id);
        if (node) node.textContent = value;
    }
    document.title = agentProfile.name;
}

async function loadAgentProfile() {
    const sequence = ++profileSequence;
    try {
        const response = await fetch("/api/agent/profile", { cache: "no-store" });
        if (!response.ok) throw new Error(`HTTP ${response.status}`);
        const profile = await response.json();
        if (sequence !== profileSequence) return;
        for (const key of ["name", "description", "welcome"]) {
            if (typeof profile?.[key] === "string" && profile[key].trim()) {
                agentProfile[key] = profile[key].trim();
            }
        }
        applyAgentProfile();
    } catch (error) {
        console.warn("Agent profile could not be loaded:", error);
    }
}
let conversationHistory = [];
let busy = false;
let activeRequest = null;
let conversationVersion = 0;

function remember(role, content) {
    conversationHistory.push({ role, content: String(content ?? "").slice(0, 12000) });
    conversationHistory = conversationHistory.slice(-MAX_HISTORY);
}

// Decode only entity tokens, never interpret an entire answer as HTML.
function normalizeAnswer(content) {
    const decoder = document.createElement("textarea");
    return String(content ?? "")
        .replace(/&(?:#[0-9]{1,8}|#x[0-9a-f]{1,8}|[a-z][a-z0-9]{1,31});/gi, entity => {
            decoder.innerHTML = entity;
            return decoder.value;
        })
        .replace(/\r\n?/g, "\n")
        .replace(/[\u202f\u00a0]/g, " ")
        .replace(/【(Source\s+\d+)】/gi, "[$1]");
}

// Display-only cleanup: retain the original answer in conversation history.
const SOURCE_REFERENCE = /(?:\[\s*Sources?\s+\d+(?:\s*[,;]\s*(?:Sources?\s+)?\d+)*\s*\]|【\s*Sources?\s+\d+(?:\s*[,;]\s*(?:Sources?\s+)?\d+)*\s*】)/gi;
function cleanDisplayText(text) {
    return text
        .replace(SOURCE_REFERENCE, "")
        .replace(/\*\*[ \t]*\*\*|__[ \t]*__/g, "")
        .replace(/[ \t]+([.,;!?])/g, "$1")
        .replace(/[ \t]+$/g, "");
}
function isDivider(line) {
    return /^\s*\\?(?:-{3,}|\*{3,}|_{3,})\s*$/.test(line);
}

function appendInline(parent, text, depth = 0) {
    text = cleanDisplayText(text);
    if (depth > 8) {
        parent.append(document.createTextNode(text));
        return;
    }
    const pattern = /(`[^`\n]+`|\*\*[^\n]+?\*\*|__[^\n]+?__|\*[^*\n]+\*)/gi;
    let offset = 0;
    for (const match of text.matchAll(pattern)) {
        parent.append(document.createTextNode(text.slice(offset, match.index)));
        const token = match[0];
        let node;
        if (token.startsWith("`")) {
            node = document.createElement("code");
            node.textContent = token.slice(1, -1);
        } else {
            const bold = token.startsWith("**") || token.startsWith("__");
            node = document.createElement(bold ? "strong" : "em");
            appendInline(node, token.slice(bold ? 2 : 1, bold ? -2 : -1), depth + 1);
        }
        parent.append(node);
        offset = match.index + token.length;
    }
    parent.append(document.createTextNode(text.slice(offset)));
}

function tableCells(line) {
    return line.trim().replace(/^\|/, "").replace(/\|$/, "").split(/(?<!\\)\|/)
        .map(cell => cell.trim().replace(/\\\|/g, "|"));
}
function isTableStart(lines, i) {
    if (i + 1 >= lines.length || !lines[i].includes("|")) return false;
    const cells = tableCells(lines[i + 1]);
    return cells.length > 1 && cells.length === tableCells(lines[i]).length && cells.every(cell => /^:?-{3,}:?$/.test(cell));
}
function listMatch(line) {
    return line.match(/^\s*(?:([-+*•])\s+|(\d+)[.)]\s+)(.+)$/);
}
function renderFormattedAnswer(container, content) {
    container.replaceChildren();
    const lines = normalizeAnswer(content)
        // Recover flattened AI bullet lists only at explicit bold labels.
        .replace(/[ \t]{2,}([-+*])\s+(?=\*\*[^\n]+?\*\*)/g, "\n$1 ")
        .split("\n");
    let i = 0;
    while (i < lines.length) {
        const line = lines[i];
        if (isDivider(line)) { i++; continue; }
        if (!cleanDisplayText(line).trim()) { i++; continue; }
        if (/^\s*```/.test(line)) {
            const pre = document.createElement("pre");
            const code = document.createElement("code");
            const body = [];
            i++;
            while (i < lines.length && !/^\s*```/.test(lines[i])) body.push(lines[i++]);
            if (i < lines.length) i++;
            code.textContent = body.map(cleanDisplayText).join("\n");
            pre.append(code); container.append(pre); continue;
        }
        if (isTableStart(lines, i)) {
            const wrapper = document.createElement("div");
            wrapper.className = "answer-table-wrap";
            wrapper.tabIndex = 0;
            wrapper.setAttribute("aria-label", "Answer table, scroll horizontally if needed");
            const table = document.createElement("table");
            table.className = "answer-table";
            const headers = tableCells(line);
            const visibleColumns = headers.map((value, index) => ({ value, index }))
                .filter(({ value }) => !/^(?:sources?|citations?|references?)$/i.test(value.replace(/[*_`]/g, "").trim()))
                .map(({ index }) => index);
            if (!visibleColumns.length) {
                i += 2;
                while (i < lines.length && lines[i].trim() && lines[i].includes("|") && tableCells(lines[i]).length === headers.length) i++;
                continue;
            }
            const head = table.createTHead().insertRow();
            for (const index of visibleColumns) {
                const value = headers[index];
                const th = document.createElement("th");
                th.scope = "col"; appendInline(th, value); head.append(th);
            }
            const tbody = table.createTBody();
            i += 2;
            while (i < lines.length && lines[i].trim() && lines[i].includes("|")) {
                const cells = tableCells(lines[i]);
                if (cells.length !== headers.length) break;
                const row = tbody.insertRow();
                visibleColumns.forEach(index => appendInline(row.insertCell(), cells[index]));
                i++;
            }
            wrapper.append(table); container.append(wrapper); continue;
        }
        const heading = line.match(/^\s*(#{1,6})\s+(.+)$/);
        if (heading) {
            const h = document.createElement(`h${Math.min(6, heading[1].length + 2)}`);
            appendInline(h, heading[2]); container.append(h); i++; continue;
        }
        const first = listMatch(line);
        if (first) {
            const ordered = Boolean(first[2]);
            const list = document.createElement(ordered ? "ol" : "ul");
            if (ordered) list.start = Number(first[2]);
            while (i < lines.length) {
                const match = listMatch(lines[i]);
                if (!match || Boolean(match[2]) !== ordered) break;
                const li = document.createElement("li");
                if (ordered) li.value = Number(match[2]);
                if (cleanDisplayText(match[3]).trim()) { appendInline(li, match[3]); list.append(li); }
                i++;
            }
            if (list.childElementCount) container.append(list); continue;
        }
        const p = document.createElement("p");
        appendInline(p, line.trim()); i++;
        while (i < lines.length && cleanDisplayText(lines[i]).trim() && !isDivider(lines[i]) && !listMatch(lines[i]) && !isTableStart(lines, i) && !/^\s*(?:#{1,6}\s|```)/.test(lines[i])) {
            p.append(document.createElement("br")); appendInline(p, lines[i++].trim());
        }
        container.append(p);
    }
}

function addMessage(role, content) {
    const article = document.createElement("article");
    article.className = `message ${role}`;
    const label = document.createElement("div");
    label.className = "message-label";
    label.textContent = role === "user" ? "You" : agentProfile.name;
    const body = document.createElement("div");
    body.className = "message-body";
    if (role === "assistant") renderFormattedAnswer(body, content);
    else body.textContent = String(content ?? "");
    article.append(label, body); messages.append(article); scrollBottom();
    return article;
}
function scrollBottom() { messages.scrollTop = messages.scrollHeight; }

async function ask(question) {
    question = String(question ?? "").trim();
    if (!question || busy) return;
    busy = true;
    const requestVersion = conversationVersion;
    const controller = new AbortController();
    activeRequest = controller;
    sendBtn.disabled = true; input.value = "";
    messages.querySelector(".welcome")?.remove();
    messages.querySelectorAll(".knowledge-navigation").forEach(panel => panel.remove());
    const previousHistory = conversationHistory.slice(-MAX_HISTORY);
    addMessage("user", question);
    const loading = addMessage("assistant", "Thinking...");
    loading.classList.add("loading");
    const startTime = performance.now();
    let timedOut = false;
    const slowTimer = setTimeout(() => {
        if (requestVersion === conversationVersion) {
            const body = loading.querySelector(".message-body");
            if (body) body.textContent = "Checking relevant knowledge and preparing your answer...";
        }
    }, 5000);
    const timeout = setTimeout(() => {
        timedOut = true;
        controller.abort();
    }, REQUEST_TIMEOUT_MS);
    try {
        const response = await fetch("/api/knowledge/ask", {
            method: "POST", headers: { "Content-Type": "application/json" },
            signal: controller.signal,
            body: JSON.stringify({ question, history: previousHistory })
        });
        let data;
        try { data = await response.json(); }
        catch (error) {
            if (error.name === "AbortError") throw error;
            throw new Error(`Unable to read server response (HTTP ${response.status}).`);
        }
        if (requestVersion !== conversationVersion) return;
        if (!response.ok || !data?.success) {
            console.warn("Knowledge API failure", response.status, data?.message);
            throw new Error(response.status === 429 ? "The service is busy. Please try again shortly." : "The server could not complete your request. Please try again.");
        }
        if (typeof data.answer !== "string" || !data.answer.trim()) throw new Error("The server returned an empty answer.");
        loading.remove();
        addMessage("assistant", data.answer);
        remember("user", question); remember("assistant", normalizeAnswer(data.answer));
        console.info(`AI response: ${((performance.now() - startTime) / 1000).toFixed(2)} seconds`);
    } catch (error) {
        if (requestVersion !== conversationVersion) return;
        loading.remove();
        if (timedOut) {
            addMessage("assistant", "The request is taking too long. Please try again.");
        } else if (error.name !== "AbortError") {
            console.error("Knowledge request failed:", error);
            addMessage("assistant", error instanceof TypeError ? "Could not connect to the server. Check your connection and try again." : error.message || "I couldn’t complete your request. Please try again.");
        }
    } finally {
        clearTimeout(slowTimer);
        clearTimeout(timeout);
        if (requestVersion === conversationVersion) {
            busy = false; activeRequest = null; sendBtn.disabled = false;
            input.focus(); scrollBottom();
        }
    }
}
form.addEventListener("submit", event => { event.preventDefault(); ask(input.value); });
input.addEventListener("keydown", event => {
    if (event.key === "Enter" && !event.shiftKey && !event.isComposing) {
        event.preventDefault(); ask(input.value);
    }
});
messages.addEventListener("click", event => {
    const suggestion = event.target instanceof Element ? event.target.closest("[data-question]") : null;
    if (suggestion) ask(suggestion.dataset.question);
});
if (newChat) {
    newChat.addEventListener("click", event => {
        event.preventDefault(); conversationVersion++;
        activeRequest?.abort(); conversationHistory = [];
        activeRequest = null; busy = false;
        messages.innerHTML = welcomeHTML;
        applyAgentProfile();
        void loadAgentProfile();
        if (typeof KnowledgeNavigation !== "undefined") {
            KnowledgeNavigation.clear(); KnowledgeNavigation.initialize();
        }
        input.value = ""; sendBtn.disabled = false; input.focus();
    });
}

// Navigation initialization is handled by index.html.
void loadAgentProfile();