# Create the course App

The course's one-time GitHub setup: the course GitHub App, the `course-ops` environment with its
two secrets, the App id variable, the rules that protect the course repo, and the `v1` tag. It
takes three steps and about ten minutes. The same steps done by hand are in
`automation/MENTOR-SETUP.md` §3, if you ever need them.

## Before you start {#before}

- The course repo is on GitHub, in the course organization (`MENTOR-SETUP.md` §5.1), and you
  have a clone of it.
- You're an **owner** of the organization.
- The GitHub CLI is logged in as you, with the scopes the setup needs:
  `gh auth login`, then `gh auth refresh -s workflow,admin:org`.
- Python 3.11 or newer, with PyYAML (`pip install pyyaml`).
- The course's Claude API key, if you have it (`MENTOR-SETUP.md` §4: a key made for the course,
  with a monthly spend cap). The command asks for it without showing it. You can also leave it
  out and add it later.
- The organization has **no** secrets called `COURSE_BOT_TOKEN` or `ANTHROPIC_API_KEY` (an older
  setup made them, and every student repo could read them). If it does, the command stops
  without changing anything and tells you how to delete them.

## 1. Create the App on GitHub {#create}

<div class="course-app-setup">
<form id="course-app-form" method="post" action="https://github.com/organizations/Pulse-11905/settings/apps/new">
<p><label>Course organization: <input id="course-app-org" value="Pulse-11905" autocomplete="off" spellcheck="false" size="24"></label></p>
<input type="hidden" name="manifest" id="course-app-manifest-field">
<p><button type="submit" class="md-button md-button--primary">Create the App on GitHub</button></p>
</form>
</div>

GitHub shows the App's settings already filled in: five repository permissions (Actions, Checks,
Contents, Issues and Pull requests: read and write; Metadata: read), installable only
on this organization (webhook starts off until you deploy the Cloud Run server in
`automation/server/README.md`). Change the name if GitHub says it's taken, then click **Create GitHub
App**. GitHub brings you back to this page with a code that works once, within an hour.

## 2. Run the command {#run}

<p id="course-app-status">After step 1, the command below has your code in it. From the course repo clone:</p>

<pre><code id="course-app-command">cd automation
python -m courseauto.mentor_setup --course-root .. --org Pulse-11905 --code &lt;the code GitHub gives you&gt;</code></pre>

It opens the App's install page in your browser: choose **All repositories** and click
**Install**. The command waits for that and does everything else itself (see
[below](#what)).

You can also skip this page: run the command **without** `--code`. It opens the same form from
your own computer and picks up the code by itself.

## 3. Push roster.yml {#push}

The command commits `roster.yml` (the App's name and id) in your clone, without pushing it. Look
at it (`git show`) and push it (`git push`). Then, in the course repo: **Actions → course-ops →
Run workflow** (minutes `0`) to confirm the App installation works, and follow
`automation/server/README.md` to connect the Cloud Run webhook (`push` + `workflow_run` events)
for instant grading without cron polling.

## What the command does {#what}

With your own GitHub login (`gh auth token`), and only after checking the organization has no
old course secrets:

- turns the code into the App's id, name and private key, and keeps them in `~/.pulse-course/`
  on your computer, never in the repo;
- creates the `course-ops` environment in the course repo, open to the `main` branch only;
- stores the App's private key (`COURSE_APP_PRIVATE_KEY`) and the Claude key
  (`ANTHROPIC_API_KEY`) as secrets of that environment, then deletes the local key file;
- sets the repo variable `COURSE_APP_ID`;
- creates the `v1` tag on `main`, if it doesn't exist yet;
- adds two rulesets to the course repo: `main` changes only through a pull request (no force
  push, no deletion), and nobody but organization owners can create, move or delete a `v*` tag;
- requires approval before workflows run on pull requests from outside contributors;
- writes the App into `roster.yml` and commits it in your clone;
- opens the App's install page and waits until the App is installed.

Running it again changes nothing that is already right, and repairs what isn't. Add `--dry-run`
to see every call it would make, without changing anything.

## What stays by hand {#by-hand}

- Installing the App on the organization: GitHub has no API for it. The command opens the page.
- Making the Claude API key and its spend cap in the Claude Console.
- Everything outside §3 of `MENTOR-SETUP.md`: the organization itself, the student team, Pages,
  the template repo.

## If something goes wrong {#trouble}

- **"The organization still has the secret(s) …":** delete them (the command prints how), and
  revoke the old bot token in its owner's GitHub settings. Then run the command again with the
  same code, if it's less than an hour old.
- **"GitHub didn't accept the code":** a code works once and for an hour. If the App exists,
  open its settings, **Generate a private key**, and run
  `python -m courseauto.mentor_setup --course-root .. --private-key <file.pem> --app-id <id> --app-slug <name>`.
- **"NOT DONE: the App isn't installed":** install it from the link the command printed, then run
  the command again (no code needed).
- **Doing it all by hand:** `automation/MENTOR-SETUP.md` §3.

<script type="application/json" id="course-app-manifest">
{
  "name": "PULSE 11905 course",
  "url": "https://pulse-11905.github.io/frc-course/",
  "description": "The FRC production-code course: grades student PRs (the check course / grade), posts hints, unlocks chapters and assigns reviewers. Handled via Cloud Run webhook (courseauto.webhook) or manual course-ops workflow. See automation/MENTOR-SETUP.md, section 3.",
  "public": false,
  "hook_attributes": {
    "url": "https://pulse-11905.github.io/frc-course/",
    "active": false
  },
  "default_permissions": {
    "actions": "write",
    "checks": "write",
    "contents": "write",
    "issues": "write",
    "pull_requests": "write",
    "metadata": "read"
  },
  "default_events": []
}
</script>
<script>
(function () {
  // The manifest above is automation/app-manifest.json (a test keeps the two equal).
  var manifest = JSON.parse(document.getElementById("course-app-manifest").textContent);
  var form = document.getElementById("course-app-form");
  var orgInput = document.getElementById("course-app-org");
  var field = document.getElementById("course-app-manifest-field");
  var command = document.getElementById("course-app-command");
  var status = document.getElementById("course-app-status");
  var params = new URLSearchParams(window.location.search);
  var login = /^[A-Za-z0-9](?:[A-Za-z0-9-]{0,38})$/;
  function show(org, code) {
    command.textContent = "cd automation\npython -m courseauto.mentor_setup --course-root .. --org " + org + " --code " + code;
  }
  if (login.test(params.get("org") || "")) {
    orgInput.value = params.get("org");
  }
  show(orgInput.value, "<the code GitHub gives you>");
  orgInput.addEventListener("input", function () {
    show(orgInput.value.trim(), "<the code GitHub gives you>");
  });
  form.addEventListener("submit", function (ev) {
    var org = orgInput.value.trim();
    if (!login.test(org)) {
      ev.preventDefault();
      window.alert("That isn't a GitHub organization name.");
      return;
    }
    var bytes = new Uint8Array(16);
    window.crypto.getRandomValues(bytes);
    var state = Array.from(bytes, function (b) { return ("0" + b.toString(16)).slice(-2); }).join("");
    window.sessionStorage.setItem("courseAppState", state);
    window.sessionStorage.setItem("courseAppOrg", org);
    var m = JSON.parse(JSON.stringify(manifest));
    m.name = org + " course";
    var site = "https://" + org.toLowerCase() + ".github.io/frc-course/";
    m.url = site;
    if (m.hook_attributes) m.hook_attributes.url = site;
    m.redirect_url = window.location.origin + window.location.pathname;
    field.value = JSON.stringify(m);
    form.action = "https://github.com/organizations/" + encodeURIComponent(org) + "/settings/apps/new?state=" + state;
  });
  var code = params.get("code");
  if (code) {
    var org = window.sessionStorage.getItem("courseAppOrg");
    if (/^[A-Za-z0-9._-]{1,100}$/.test(code) && org && params.get("state") === window.sessionStorage.getItem("courseAppState")) {
      show(org, code);
      status.textContent = "GitHub created the App. Run this from the course repo clone within the hour (the code works once):";
      document.getElementById("run").scrollIntoView();
    } else {
      status.textContent = "This code didn't come from the form in this browser tab. Create the App again, or run the command without --code.";
    }
  }
})();
</script>
