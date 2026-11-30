const KnowledgeNavigation = (() => {
    let menus = [];
    let selectedMenu = null;
    let selectedSubMenu = null;
    let panel = null;
    let version = 0;
    let loadSequence = 0;
    let submitting = false;
    let view = 'main';

    function element(tag, className, content) {
        const node = document.createElement(tag);
        if (className) node.className = className;
        if (content !== undefined) node.textContent = content;
        return node;
    }

    function removePanel() {
        panel?.remove();
        panel = null;
    }

    function blocked() { return busy || submitting; }

    function createPanel() {
        const messages = document.getElementById('messages');
        if (!messages) return null;
        messages.querySelector('.welcome')?.remove();
        removePanel();
        panel = element('section', 'knowledge-navigation');
        messages.append(panel);
        return panel;
    }

    function createOption(label, action) {
        const button = element('button', 'knowledge-option');
        button.type = 'button';
        const circle = element('span', 'knowledge-option-circle');
        const arrow = element('span', 'knowledge-option-arrow', '›');
        circle.setAttribute('aria-hidden', 'true');
        arrow.setAttribute('aria-hidden', 'true');
        button.append(circle, element('span', 'knowledge-option-label', label), arrow);
        button.onclick = () => { if (!blocked()) action(); };
        return button;
    }

    function renderMenu(message, options, controls = [], shouldScroll = true) {
        const container = createPanel();
        if (!container) return;
        container.append(element('div', 'knowledge-menu-message', message));
        if (options.length) {
            const list = element('div', 'knowledge-menu-options');
            options.forEach(option => list.append(createOption(option.label, option.action)));
            container.append(list);
        }
        if (controls.length) {
            const row = element('div', 'knowledge-menu-controls');
            controls.forEach(control => {
                const button = element('button', 'knowledge-nav-button', control.label);
                button.type = 'button';
                button.onclick = () => { if (!blocked()) control.action(); };
                row.append(button);
            });
            container.append(row);
        }
        if (shouldScroll) scrollBottom();
    }

    function mainControl() {
        return { label: 'Back to Main Menu', action: () => showMainMenu() };
    }

    function showMainMenu(shouldScroll = true) {
        view = 'main';
        selectedMenu = null;
        selectedSubMenu = null;
        const welcome = typeof agentProfile !== 'undefined' && agentProfile.welcome
            ? agentProfile.welcome : 'Welcome! Choose a topic or ask your question.';
        renderMenu(menus.length ? welcome : 'Menus are unavailable. You can still ask questions directly.',
            menus.map(menu => ({ label: menu.title, action: () => showSubMenus(menu) })),
            menus.length ? [] : [{ label: 'Retry menus', action: initialize }], shouldScroll);
    }

    function questions(sub) {
        return (Array.isArray(sub?.quickQuestions) ? sub.quickQuestions : [])
            .filter(item => typeof item?.question === 'string' && item.question.trim());
    }

    function showSubMenus(menu, shouldScroll = true) {
        view = 'submenus';
        selectedMenu = menu;
        selectedSubMenu = null;
        renderMenu(`Select an option from ${menu.title}:`, menu.subMenus.map(sub => ({
            label: sub.title,
            action: () => {
                selectedSubMenu = sub;
                const items = questions(sub);
                if (items.length === 1) void submitQuestion(items[0]);
                else showQuestions(sub);
            }
        })), [mainControl()], shouldScroll);
    }

    function showQuestions(sub, shouldScroll = true) {
        view = 'questions';
        selectedSubMenu = sub;
        const items = questions(sub);
        renderMenu(items.length ? `Select a question about ${sub.title}:` : 'No quick questions available. You can type your question below.',
            items.map(item => ({ label: item.label || item.question, action: () => submitQuestion(item) })),
            [{ label: 'Previous Menu', action: () => showSubMenus(selectedMenu) }, mainControl()], shouldScroll);
    }

    function showAfterAnswer(menu, shouldScroll = true) {
        view = 'answered';
        renderMenu('What would you like to do next?', [], [
            ...(menu ? [{ label: `More ${menu.title} questions`, action: () => showSubMenus(menu) }] : []),
            mainControl()
        ], shouldScroll);
    }

    async function submitQuestion(item) {
        if (blocked() || typeof item?.question !== 'string' || !item.question.trim()) return;
        const currentVersion = version;
        const menu = selectedMenu;
        submitting = true;
        removePanel();
        try {
            await ask(item.question);
        } catch (error) {
            console.error('Question submission failed:', error);
        } finally {
            if (currentVersion === version) {
                submitting = false;
                if (!busy) showAfterAnswer(menu);
            }
        }
    }

    async function refreshMenus(force = false) {
        if (blocked()) return;
        const currentVersion = version;
        const sequence = ++loadSequence;
        try {
            const response = await fetch('/api/navigation', { cache: 'no-store' });
            if (!response.ok) throw new Error(`Menu request failed (HTTP ${response.status})`);
            const data = await response.json();
            if (!Array.isArray(data)) throw new Error('Invalid menu response');
            if (currentVersion !== version || sequence !== loadSequence) return;
            menus = data.filter(m => m && typeof m.title === 'string' && Array.isArray(m.subMenus))
                .map(m => ({ ...m, subMenus: m.subMenus.filter(s => s && typeof s.title === 'string') }));
            if (blocked() || (!force && !panel?.isConnected)) return;
            const menu = menus.find(m => m.id === selectedMenu?.id);
            const sub = menu?.subMenus.find(s => s.id === selectedSubMenu?.id);
            if (view === 'answered') showAfterAnswer(menu, force);
            else if (menu && sub && view === 'questions') {
                selectedMenu = menu;
                showQuestions(sub, force);
            } else if (menu) showSubMenus(menu, force);
            else showMainMenu(force);
        } catch (error) {
            console.error('Menu loading failed:', error);
            if (force && currentVersion === version && sequence === loadSequence && !blocked()) {
                renderMenu('Menus could not be loaded. You can still ask questions directly.', [],
                    [{ label: 'Retry menus', action: initialize }]);
            }
        }
    }

    async function initialize() { await refreshMenus(true); }

    function clear() {
        version++;
        loadSequence++;
        submitting = false;
        removePanel();
        selectedMenu = null;
        selectedSubMenu = null;
        view = 'main';
    }

    return { initialize, showMainMenu, refreshMenus, clear };
})();