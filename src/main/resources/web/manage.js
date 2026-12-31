"use strict";
let admin;
const numberField = (name, title, max) =>
  field(
    title,
    `<input name="${name}" type="number" required min="1" max="${max}" step="1" value="${admin.settings[name]}">`,
  );
const saveThenRefresh = async (path, data) => {
  await api(path, data);
  location.reload();
};

async function management(section) {
  let title,
    rows = "",
    add = "";
  if (section !== "account") admin = await api("admin");
  switch (section) {
    case "applications":
      title = "Applications";
      add = action("new-app", "Add application", "plus", "primary");
      rows =
        admin.apps
          .map((a) =>
            line(
              a.name,
              "Application ID " + a.id,
              `<a href="/builds?app=${a.id}" class="link">View builds</a>` +
                action("rename", "Rename", "", "btn", a.id),
            ),
          )
          .join("") ||
        '<div class="empty"><h2>Create your first application</h2><p class="muted">You only need a name. The application ID is generated for CI.</p></div>';
      break;
    case "users":
      title = "Users";
      add = action("new-user", "Add user", "plus", "primary");
      rows = admin.users
        .map((u) =>
          line(
            u.name,
            `${u.role} · ${u.active ? "Active" : "Disabled"} · ${u.enrolled ? "TOTP enabled" : "Enrollment pending"}`,
            u.id === user.id
              ? '<a class="link" href="/account">My account</a>'
              : action("manage", "Manage", "", "btn", u.id),
          ),
        )
        .join("");
      break;
    case "settings": {
      title = "Settings";
      const s = admin.settings;
      rows =
        line(
          "Upload limits",
          `APK up to ${s.apk} MB · ZIP up to ${s.zip} MB`,
          action("limits", "Edit limits", "edit"),
        ) +
        line(
          "Upload chunk size",
          "For new browser uploads only.",
          action("chunk", s.chunk + " MiB", "edit"),
        ) +
        line(
          "Incomplete upload expiry",
          "Time since the last saved chunk. Pausing keeps the clock running.",
          "<b>2 hours</b>",
        ) +
        line(
          "Retention",
          "Newest unpinned builds per app, branch and type. Pins are kept separately.",
          action("retention", s.retention + " builds", "edit"),
        ) +
        line(
          "Storage",
          `${(admin.usage / 1e6).toFixed(1)} MB in published files`,
          `<b>${(admin.capacity / 1e9).toFixed(2)} GB free</b>`,
        ) +
        line(
          "CI token",
          "Global · Upload only · " +
            (!s.tokenActive
              ? "Inactive"
              : s.lastUsed
                ? "Last used " + new Date(s.lastUsed).toLocaleString()
                : "Active, never used"),
          action("token", "Manage token"),
        );
      break;
    }
    case "account":
      title = "My account";
      rows =
        line(
          user.name,
          user.role,
          action("logout", "Sign out", "exit", "link"),
        ) +
        line(
          "Password",
          "Changing your password signs you out on all devices.",
          action("change-password", "Change password"),
        ) +
        line(
          "Authenticator",
          "Time-based one-time codes are required at sign-in.",
          action("replace-totp", "Set up again"),
        );
  }
  $("main").innerHTML =
    `<div class="narrow">${back}${slab(title, add)}<div class="card admin">${rows}</div></div>`;
}

async function manageAction(cmd, id) {
  const s = admin?.settings;
  const target = admin && byId(admin.users, id);
  switch (cmd) {
    case "new-app":
    case "rename": {
      const app = byId(admin.apps, id);
      dialogForm(
        app ? "Rename application" : "Add application",
        field(
          "Name",
          `<input name="name" required maxlength="80" value="${clean(app?.name)}">`,
        ),
        "Save",
        (d) => saveThenRefresh("apps", { ...d, id }),
      );
      break;
    }
    case "new-user":
      dialogForm(
        "Add user",
        username +
          field("Role", select("role", ["QA", "Developer"], "QA")) +
          pwd("password", "Initial password") +
          "<small>Use at least 12 characters. The user will set up an authenticator on first sign-in. Developers can manage all users and settings.</small>",
        "Create account",
        (data) => saveThenRefresh("users", data),
      );
      break;
    case "manage":
      pop(
        target.name,
        `<small>Each action signs this user out on all devices.</small>` +
          action(
            "role",
            "Change role to " + (target.role === "QA" ? "Developer" : "QA"),
            "",
            "btn",
            id,
          ) +
          action("reset-password", "Reset password", "", "btn", id) +
          action("reset", "Reset authenticator", "", "btn", id) +
          action("revoke", "Revoke all sessions", "", "btn", id) +
          action(
            target.active ? "disable" : "enable",
            target.active ? "Disable user" : "Enable user",
            "",
            "btn",
            id,
          ),
      );
      break;
    case "reset-password":
      dialogForm(
        "Reset password for " + target.name,
        pwd("password", "New password (12+ characters)"),
        "Save password",
        (data) =>
          saveThenRefresh("users/" + id, { ...data, action: "password" }),
      );
      break;
    case "role":
    case "enable":
    case "disable":
    case "reset":
    case "revoke": {
      const role = target.role === "QA" ? "Developer" : "QA";
      const prompts = {
        role:
          "Change the role to " +
          role +
          "? Developers can manage users and tokens.",
        enable: "Enable this account?",
        disable: "Disable access?",
        reset:
          "Reset TOTP? Whoever signs in with the password next will enroll a new authenticator.",
        revoke: "Sign out on all devices?",
      };
      if (confirm(target.name + " — " + prompts[cmd]))
        await saveThenRefresh("users/" + id, { action: cmd, role });
      break;
    }
    case "change-password":
      dialogForm(
        "Change password",
        pwd("current", "Current password", true) +
          pwd("password", "New password (12+ characters)") +
          pwd("confirm", "Confirm new password"),
        "Change and sign out",
        async (d) => {
          if (d.confirm !== d.password) throw Error("Passwords do not match.");
          await api("account", d);
          location.assign("/login");
        },
      );
      break;
    case "replace-totp":
      dialogForm(
        "Replace authenticator",
        "<small>Enter your password and a fresh code from your current authenticator. Your old setup works until you verify the new one.</small>" +
          pwd("password", "Password", true) +
          field(
            "Current code",
            '<input name="code" required inputmode="numeric" pattern="[0-9]{6}" maxlength="6">',
          ),
        "Start setup",
        (d) => saveThenRefresh("account/enroll", d),
      );
      break;
    case "limits":
    case "chunk":
    case "retention": {
      const fields = {
        limits: [
          "Upload limits",
          numberField("apk", "APK limit in MB", admin.ceiling) +
            numberField("zip", "ZIP limit in MB", admin.ceiling),
          `1–${admin.ceiling} MB per file. Applies to new transfers only. Your proxy must also allow the request.`,
        ],
        chunk: [
          "Upload chunk size",
          numberField(
            "chunk",
            "Chunk size in MiB",
            Math.floor((admin.ceiling * 1e6) / 1048576),
          ),
          "Small chunks make retries faster. Large chunks need fewer requests. Existing uploads keep their original size.",
        ],
        retention: [
          "Build retention",
          numberField("retention", "Unpinned builds to keep", 10000),
          "Lowering the limit immediately deletes excess builds in every group. Pinned builds are kept.",
        ],
      };
      const [title, html, help] = fields[cmd];
      dialogForm(
        title,
        html + `<small>${help}</small>`,
        "Save changes",
        (data) => {
          if (
            data.retention &&
            Number(data.retention) < s.retention &&
            !confirm(
              "Delete older unpinned builds beyond this limit? This cannot be undone.",
            )
          )
            return;
          return saveThenRefresh("settings", {
            apk: s.apk,
            zip: s.zip,
            chunk: s.chunk,
            retention: s.retention,
            ...data,
          });
        },
      );
      break;
    }
    case "token":
      pop(
        "CI token",
        "<small>One token can upload to every application. Rotating or revoking it invalidates the previous token immediately.</small>" +
          action(
            "rotate",
            s.tokenActive ? "Rotate token" : "Generate token",
            "",
            "primary",
          ) +
          (s.tokenActive
            ? action("revoke-token", "Revoke token", "", "btn danger")
            : ""),
      );
      break;
    case "revoke-token":
      if (confirm("Revoke the current CI token?"))
        await saveThenRefresh("token", { action: "revoke" });
      break;
    case "rotate": {
      if (
        s.tokenActive &&
        !confirm("Invalidate the old token and generate a new one?")
      )
        return;
      const result = await api("token", { action: "rotate" });
      pop(
        "Save your CI token",
        `<small>Shown once. Save it in a masked, protected CI variable named DISTRIBUTION_TOKEN.</small><code id="token-value" class="copyable">${clean(result.token)}</code>${action("copy-token", "Copy token", "link", "primary")}`,
      );
      modal.addEventListener("close", () => location.reload(), { once: true });
      break;
    }
    case "copy-token":
      await navigator.clipboard.writeText($("#token-value").textContent);
      $("[data-do=copy-token]").textContent = "Copied";
      break;
  }
}
