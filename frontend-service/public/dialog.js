// One dialog for every question the page asks: confirm an action, or enter one line of text. It replaces the
// browser's confirm() and prompt(), names the action on its button, and puts the focus on the safe choice.
(function () {
  let active = Promise.resolve();

  function element(tag, className, text) {
    const node = document.createElement(tag);
    if (className) node.className = className;
    if (text) node.textContent = text;
    return node;
  }

  function show({ title, message, confirmLabel = "Continue", cancelLabel = "Cancel", danger = false, field }) {
    return new Promise(resolve => {
      const returnTo = document.activeElement;
      const dialog = element("dialog", "app-dialog");
      dialog.id = "app-dialog";
      const form = element("form");
      form.method = "dialog";
      const heading = element("h2", null, title);
      heading.id = "app-dialog-title";
      dialog.setAttribute("aria-labelledby", heading.id);
      form.append(heading);
      if (message) {
        const text = element("p", null, message);
        text.id = "app-dialog-message";
        dialog.setAttribute("aria-describedby", text.id);
        form.append(text);
      }
      let input;
      if (field) {
        const label = element("label", null, field.label);
        input = element("input");
        input.type = "text";
        input.id = "app-dialog-input";
        input.maxLength = field.maxLength || 200;
        input.autocomplete = "off";
        input.required = true;
        label.append(input);
        form.append(label);
      }
      const actions = element("div", "app-dialog-actions");
      const cancel = element("button", "button secondary", cancelLabel);
      cancel.type = "button";
      cancel.id = "app-dialog-cancel";
      const confirm = element("button", danger ? "button app-dialog-danger" : "button primary", confirmLabel);
      confirm.type = "submit";
      confirm.id = "app-dialog-confirm";
      actions.append(cancel, confirm);
      form.append(actions);
      dialog.append(form);
      let answer = field ? null : false;
      cancel.addEventListener("click", () => dialog.close());
      form.addEventListener("submit", event => {
        event.preventDefault();
        if (input && !input.value.trim()) {
          input.setCustomValidity("Enter a value.");
          input.reportValidity();
          return;
        }
        answer = input ? input.value.trim() : true;
        dialog.close();
      });
      input?.addEventListener("input", () => input.setCustomValidity(""));
      // Keys pressed in the dialog are not for the page behind it, where Escape closes panels.
      dialog.addEventListener("keydown", event => event.stopPropagation());
      // Escape closes the dialog too and leaves the answer at "no".
      dialog.addEventListener("close", () => {
        dialog.remove();
        if (returnTo?.isConnected) returnTo.focus();
        resolve(answer);
      });
      document.body.append(dialog);
      dialog.showModal();
      (input || (danger ? cancel : confirm)).focus();
    });
  }

  // Questions are asked one at a time.
  function ask(options) {
    const next = active.then(() => show(options));
    active = next.catch(() => {});
    return next;
  }

  window.RagDialog = Object.freeze({
    /** Resolves to true only when the person chose the named action. */
    confirm: options => ask(options),
    /** Resolves to the trimmed text, or null when cancelled. */
    prompt: ({ label, maxLength, ...options }) => ask({ ...options, field: { label, maxLength } })
  });
})();
