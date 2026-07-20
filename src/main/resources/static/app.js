(() => {
    const form = document.getElementById('chatForm');
    const input = document.getElementById('promptInput');
    const sendButton = document.getElementById('sendButton');
    const sendIcon = document.getElementById('sendIcon');
    const toggle = document.getElementById('webSearchToggle');
    const networkDot = document.getElementById('networkDot');
    const networkText = document.getElementById('networkText');
    const modeLabel = document.getElementById('modeLabel');
    const messageList = document.getElementById('messageList');
    const emptyState = document.getElementById('emptyState');
    const conversation = document.getElementById('conversation');
    const clearButton = document.getElementById('clearButton');
    const sessionStatus = document.getElementById('sessionStatus');
    const statusLine = sessionStatus.parentElement;
    const messageCount = document.getElementById('messageCount');
    const characterCount = document.getElementById('characterCount');

    const messages = [];
    let controller = null;
    let isGenerating = false;

    form.addEventListener('submit', event => {
        event.preventDefault();
        if (isGenerating) {
            controller.abort();
            return;
        }
        sendMessage();
    });

    input.addEventListener('input', () => {
        characterCount.textContent = String(input.value.length);
        autoResize();
    });

    input.addEventListener('keydown', event => {
        if (event.key === 'Enter' && !event.shiftKey && !event.isComposing) {
            event.preventDefault();
            form.requestSubmit();
        }
    });

    toggle.addEventListener('change', updateNetworkState);

    clearButton.addEventListener('click', () => {
        if (controller) controller.abort();
        messages.length = 0;
        messageList.replaceChildren();
        emptyState.hidden = false;
        updateMessageCount();
        setBusy(false);
        input.focus();
    });

    async function sendMessage() {
        const content = input.value.trim();
        if (!content) return;

        emptyState.hidden = true;
        messages.push({ role: 'user', content });
        appendMessage('user', content);
        updateMessageCount();

        input.value = '';
        characterCount.textContent = '0';
        autoResize();
        setBusy(true);

        const assistantMessage = { role: 'assistant', content: '' };
        const assistantElement = appendMessage('assistant', '');
        const contentElement = assistantElement.querySelector('.message-content');
        contentElement.classList.add('typing-cursor');
        controller = new AbortController();
        let processView = null;

        try {
            const response = await fetch('/v1/chat/completions', {
                method: 'POST',
                headers: { 'Content-Type': 'application/json' },
                body: JSON.stringify({
                    model: 'deepseek-chat',
                    messages,
                    stream: true,
                    web_search: toggle.checked,
                    include_agent_process: toggle.checked
                }),
                signal: controller.signal
            });

            if (!response.ok) {
                const errorBody = await response.json().catch(() => null);
                throw new Error(errorBody?.error?.message || `请求失败 (${response.status})`);
            }
            if (!response.body) throw new Error('浏览器不支持流式响应');

            await consumeSse(
                response.body,
                delta => {
                    assistantMessage.content += delta;
                    contentElement.innerHTML = renderContent(assistantMessage.content);
                    scrollToLatest();
                },
                processEvent => {
                    if (!processView) processView = createProcessView(assistantElement);
                    updateProcessView(processView, processEvent);
                    scrollToLatest();
                }
            );

            if (processView) finishProcessView(processView, false);

            if (assistantMessage.content) {
                messages.push(assistantMessage);
            } else {
                contentElement.innerHTML = '<p>未收到回答。</p>';
            }
        } catch (error) {
            if (processView) finishProcessView(processView, error.name !== 'AbortError');
            if (error.name === 'AbortError') {
                if (assistantMessage.content) messages.push(assistantMessage);
            } else {
                contentElement.innerHTML = `<p class="error-text">${escapeHtml(error.message)}</p>`;
            }
        } finally {
            contentElement.classList.remove('typing-cursor');
            controller = null;
            setBusy(false);
            updateMessageCount();
            input.focus();
        }
    }

    async function consumeSse(stream, onDelta, onProcess) {
        const reader = stream.getReader();
        const decoder = new TextDecoder('utf-8');
        let buffer = '';

        while (true) {
            const { value, done } = await reader.read();
            buffer += decoder.decode(value || new Uint8Array(), { stream: !done });
            buffer = buffer.replace(/\r\n/g, '\n');
            const events = buffer.split('\n\n');
            buffer = events.pop() || '';

            for (const event of events) {
                const lines = event.split('\n');
                const eventName = lines
                    .find(line => line.startsWith('event:'))
                    ?.slice(6).trim() || 'message';
                const data = lines
                    .filter(line => line.startsWith('data:'))
                    .map(line => line.slice(5).trimStart())
                    .join('\n');
                if (!data || data === '[DONE]') continue;

                const payload = JSON.parse(data);
                if (payload.error) throw new Error(payload.error.message || 'Agent 请求失败');
                if (eventName === 'agent_process') {
                    onProcess(payload);
                    continue;
                }
                const delta = payload.choices?.[0]?.delta?.content;
                if (delta) onDelta(delta);
            }

            if (done) break;
        }
    }

    function appendMessage(role, content) {
        const article = document.createElement('article');
        article.className = `message ${role}`;

        const label = document.createElement('div');
        label.className = 'message-role';
        label.textContent = role === 'user' ? 'YOU' : 'AGENT';

        const body = document.createElement('div');
        body.className = 'message-body';

        const messageContent = document.createElement('div');
        messageContent.className = 'message-content';
        messageContent.innerHTML = renderContent(content);
        body.append(messageContent);

        article.append(label, body);
        messageList.append(article);
        scrollToLatest();
        return article;
    }

    function createProcessView(assistantElement) {
        const panel = document.createElement('details');
        panel.className = 'process-panel';
        panel.open = true;

        const summary = document.createElement('summary');
        const caret = document.createElement('span');
        caret.className = 'process-caret';
        caret.textContent = '›';
        const title = document.createElement('span');
        title.className = 'process-title';
        title.textContent = '联网过程';
        const status = document.createElement('span');
        status.className = 'process-status';
        status.textContent = '准备中';
        summary.append(caret, title, status);

        const list = document.createElement('ol');
        list.className = 'process-list';
        panel.append(summary, list);
        assistantElement.querySelector('.message-body').prepend(panel);
        return { panel, list, status, entries: new Map(), searchCount: 0 };
    }

    function updateProcessView(view, event) {
        if (event.type === 'research_started') {
            view.status.textContent = '判断中';
            addSimpleProcessStep(view, '分析问题', event.message);
            return;
        }

        if (event.type === 'research_round_started') {
            view.status.textContent = `规划第 ${event.round} 轮`;
            return;
        }

        if (event.type === 'tool_started') {
            view.searchCount += 1;
            view.status.textContent = `搜索 ${view.searchCount}`;
            const step = createProcessStep('Tavily 搜索', '进行中', true);
            appendProcessField(step, 'INPUT', event.input?.query || JSON.stringify(event.input));
            view.entries.set(event.call_id, step);
            view.list.append(step);
            return;
        }

        if (event.type === 'tool_completed') {
            const step = view.entries.get(event.call_id);
            if (!step) return;
            step.classList.remove('is-running');
            step.querySelector('.process-step-badge').textContent = '已返回';
            appendToolOutput(step, event.output);
            view.status.textContent = '整理结果';
            return;
        }

        if (event.type === 'research_completed') {
            view.status.textContent = '检索完成';
            return;
        }

        if (event.type === 'answer_started') {
            view.status.textContent = '生成回答';
        }
    }

    function createProcessStep(titleText, badgeText, running) {
        const step = document.createElement('li');
        step.className = `process-step${running ? ' is-running' : ''}`;
        const head = document.createElement('div');
        head.className = 'process-step-head';
        const title = document.createElement('span');
        title.className = 'process-step-title';
        title.textContent = titleText;
        const badge = document.createElement('span');
        badge.className = 'process-step-badge';
        badge.textContent = badgeText;
        head.append(title, badge);
        step.append(head);
        return step;
    }

    function addSimpleProcessStep(view, title, message) {
        const step = createProcessStep(title, '完成', false);
        if (message) appendProcessField(step, 'STATUS', message);
        view.list.append(step);
    }

    function appendProcessField(step, labelText, value) {
        const field = document.createElement('div');
        field.className = 'process-field';
        const label = document.createElement('span');
        label.className = 'process-field-label';
        label.textContent = labelText;
        const content = document.createElement('code');
        content.className = 'process-query';
        content.textContent = value || '-';
        field.append(label, content);
        step.append(field);
    }

    function appendToolOutput(step, output) {
        const field = document.createElement('div');
        field.className = 'process-field';
        const label = document.createElement('span');
        label.className = 'process-field-label';
        label.textContent = 'OUTPUT';
        field.append(label);

        if (output?.answer) {
            const answer = document.createElement('p');
            answer.className = 'process-answer';
            answer.textContent = output.answer;
            field.append(answer);
        }

        if (Array.isArray(output?.results) && output.results.length) {
            const results = document.createElement('ul');
            results.className = 'process-results';
            output.results.slice(0, 5).forEach(result => {
                const item = document.createElement('li');
                const link = document.createElement('a');
                link.textContent = result.title || result.url || '搜索结果';
                if (typeof result.url === 'string' && /^https?:\/\//.test(result.url)) {
                    link.href = result.url;
                    link.target = '_blank';
                    link.rel = 'noopener noreferrer';
                }
                item.append(link);
                if (result.content) {
                    const excerpt = document.createElement('p');
                    excerpt.textContent = result.content;
                    item.append(excerpt);
                }
                results.append(item);
            });
            field.append(results);
        }

        if (output?.error) {
            const error = document.createElement('p');
            error.className = 'process-answer';
            error.textContent = output.error;
            field.append(error);
        }
        step.append(field);
    }

    function finishProcessView(view, failed) {
        view.status.textContent = failed ? '过程异常' : '过程完成';
        view.list.querySelectorAll('.is-running').forEach(item => item.classList.remove('is-running'));
    }

    function renderContent(value) {
        const safe = escapeHtml(value);
        const withCode = safe.replace(/`([^`]+)`/g, '<code>$1</code>');
        const withBold = withCode.replace(/\*\*([^*]+)\*\*/g, '<strong>$1</strong>');
        const withMarkdownLinks = withBold.replace(
            /\[([^\]]+)]\((https?:\/\/[^\s<>&\")]+)\)/g,
            '<a href="$2" target="_blank" rel="noopener noreferrer">$1</a>'
        );
        const withLinks = withMarkdownLinks.replace(
            /(^|[\s>])(https?:\/\/[^\s<>&\"]+)/g,
            '$1<a href="$2" target="_blank" rel="noopener noreferrer">$2</a>'
        );
        return withLinks.split(/\n{2,}/)
            .map(paragraph => `<p>${paragraph.replace(/\n/g, '<br>')}</p>`)
            .join('');
    }

    function escapeHtml(value) {
        return value
            .replace(/&/g, '&amp;')
            .replace(/</g, '&lt;')
            .replace(/>/g, '&gt;')
            .replace(/"/g, '&quot;')
            .replace(/'/g, '&#039;');
    }

    function autoResize() {
        input.style.height = 'auto';
        input.style.height = `${Math.min(input.scrollHeight, 180)}px`;
    }

    function scrollToLatest() {
        requestAnimationFrame(() => {
            conversation.scrollTop = conversation.scrollHeight;
        });
    }

    function setBusy(busy) {
        isGenerating = busy;
        sessionStatus.textContent = busy ? (toggle.checked ? '检索与生成中' : '生成中') : '就绪';
        statusLine.classList.toggle('is-busy', busy);
        sendButton.classList.toggle('is-stop', busy);
        sendButton.title = busy ? '停止生成' : '发送';
        sendButton.setAttribute('aria-label', busy ? '停止生成' : '发送');
        sendIcon.textContent = busy ? '■' : '↑';
        toggle.disabled = busy;
    }

    function updateNetworkState() {
        const enabled = toggle.checked;
        networkText.textContent = enabled ? '联网搜索' : '仅模型';
        modeLabel.textContent = enabled ? 'WEB ON' : 'WEB OFF';
        networkDot.style.background = enabled ? 'var(--signal)' : '#90938f';
    }

    function updateMessageCount() {
        messageCount.textContent = String(messages.length).padStart(2, '0');
    }

    updateNetworkState();
    updateMessageCount();
    input.focus();
})();
