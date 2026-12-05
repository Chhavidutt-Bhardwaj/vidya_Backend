# Runbook: seeded default credentials and the first Super Admin

**Applies to:** every database migrated by Vidya (dev, staging, **production**).
**Background:** Task 2.1, see `SuperUserDataInitializer`.

## 1. What the problem is

Master migrations **V18** and **V22** create four accounts in every database. They have a
password **hash that is committed to source control**:

| Account | Role from the seed |
|---|---|
| `superuser@vidya.io` | PLATFORM_SUPER_ADMIN |
| `admin@vidya.io` | PLATFORM_SUPER_ADMIN |
| `agency.lead@edupartners.org` | COMMUNITY_ADMIN |
| `agent.rahul@edupartners.org` | FIELD_AGENT |

On every start, earlier versions of `SuperUserDataInitializer` did the following to
`superuser@` and `admin@`:
- **forced the hardcoded password `Password@123`** onto them
- reactivated and unlocked them
- forced their role back to Super Admin

On any database the old version ever started against, those two accounts accept that
password.

The current version **never changes any account**. It only **detects** the problem. When
an account is still exposed, every start logs:

```
[SECURITY] N account(s) still use PUBLICLY KNOWN credentials ...
```

The check covers:
- the four seeded rows, found by their fixed ids (`a0000000-0000-0000-0000-00000000000{0..3}`)
  **and** by email, so renaming them doesn't hide them;
- **every** account whose password hash equals a hash published in V18/V22.

The published hashes are read from the configured master migration location
(`vidya.flyway.master.locations`: `classpath:`, `filesystem:` or no prefix). If they can't
be read, the log shows `[SECURITY CHECK INCOMPLETE]` instead of "check passed", and the
bootstrap (section 6) refuses to run until this is fixed.

Each listed account shows its role, its status, whether it is a seeded account or another
account (with its user code), and one of two reasons:
- `accepts the published default password`
- `still has the password hash published in migrations V18/V22`

**Treat every listed account as compromised.** Migrations V18/V22 must **not** be edited;
Flyway checksum validation would stop the application from starting.

## 2. Ground rules for every step below

- Do it in a maintenance window, on the **master** database, after a backup.
- Run each change inside a transaction (`BEGIN; ... COMMIT;`), and check the row counts
  before you commit.
- Never paste a real password into a shell command, a ticket, chat or an SQL file. Only the
  **hash** goes into SQL.
- Keep a record of who did what and when (change ticket).

## 3. Check which accounts are affected (read-only)

Start the application and look for the `[SECURITY]` block in the log. Or list the accounts
(this shows no secrets):

```sql
SELECT id, email, platform_role, status, failed_login_attempts, locked_until, last_login_at
FROM platform_user
WHERE email IN ('superuser@vidya.io', 'admin@vidya.io',
                'agency.lead@edupartners.org', 'agent.rahul@edupartners.org')
   OR id IN ('a0000000-0000-0000-0000-000000000000', 'a0000000-0000-0000-0000-000000000001',
             'a0000000-0000-0000-0000-000000000002', 'a0000000-0000-0000-0000-000000000003');
```

Accounts that only carry a **copied** published hash are listed in the `[SECURITY]` block by
email and user code.

For each account, decide whether it is **needed**:
- **Not needed** (demo/seed accounts nobody uses): **suspend** it (section 4).
- **Needed:** **rotate** its password (section 5).
- **No real Super Admin exists yet:** first create one with the one-time bootstrap
  (section 6), then suspend the seeded Super Admins.

## 4. Suspend an account that is not needed (recommended for seed accounts)

A `SUSPENDED` account cannot sign in. Login rejects it, and existing sessions stop working on
their next request. The application never reactivates it again.

```sql
BEGIN;

UPDATE platform_user
SET status = 'SUSPENDED', updated_at = NOW()
WHERE email IN ('agency.lead@edupartners.org', 'agent.rahul@edupartners.org');  -- adjust the list
-- expect: one row per email

-- End their sessions and refresh tokens straight away (see section 7)

COMMIT;
```

## 5. Rotate the password of an account that is needed

There is no change-password screen or API yet (planned as a separate task), so rotation is
done in the database.

### 5.1 Create the BCrypt hash on a trusted machine

The password must be at least 12 characters, with upper case, lower case, a digit and a
symbol. Use a password manager to generate it. These commands **prompt** for the password, so
it never appears in shell history or the process list:

```bash
# Option A: Apache htpasswd (macOS built-in; Debian/Ubuntu package apache2-utils)
htpasswd -nBC 12 "" | tr -d ':\n'; echo

# Option B: Python with the 'bcrypt' package
python3 -c 'import bcrypt,getpass; print(bcrypt.hashpw(getpass.getpass().encode(), bcrypt.gensalt(12)).decode())'
```

The output starts with `$2y$12$` or `$2b$12$`. Vidya's `BCryptPasswordEncoder` accepts both.
Give the **plain password** to the account owner through your password manager, never by
email or chat.

### 5.2 Store the hash and clear any lockout

```sql
BEGIN;

UPDATE platform_user
SET password_hash = '<paste the hash from 5.1>',
    failed_login_attempts = 0,
    locked_until = NULL,
    updated_at = NOW()
WHERE email = 'admin@vidya.io';          -- one account at a time
-- expect: UPDATE 1

-- Then end its existing sessions (section 7)

COMMIT;
```

### 5.3 Verify

1. The owner signs in with the new password, and `Password@123` no longer works.
2. Restart the application. The account must **not** appear in the `[SECURITY]` block.

## 6. Create the first real Super Admin (one-time bootstrap)

The bootstrap is for a database that has no Super Admin of its own. That means none other than
the two seeded ones, which can't be trusted because their credentials are public. The seeded
accounts neither allow the bootstrap nor block it.

It creates **one** account, **once per database**, and only when **all** of these hold:

| Condition | Why |
|---|---|
| `VIDYA_BOOTSTRAP_SUPER_ADMIN_ENABLED=true` is set explicitly | Off by default in every profile, including `prod` |
| `VIDYA_BOOTSTRAP_SUPER_ADMIN_EMAIL` and `VIDYA_BOOTSTRAP_SUPER_ADMIN_PASSWORD` are set | No default credentials exist anywhere |
| The password is strong and is not `Password@123` | Checked before anything is written |
| The email is not one of the four seeded emails, and no account uses it | Existing accounts are never modified |
| The published-credential check could be completed (no `[SECURITY CHECK INCOMPLETE]`) | It never runs on an unverified safety check |
| No account other than the two **unmodified** seeded Super Admins is, or can become, a full super user (see below) | It cannot be used to add extra admins later |
| The bootstrap has never completed on this database | A permanent marker row in `audit_log` (`entity_type = 'PLATFORM_SUPER_ADMIN_BOOTSTRAP'`). A flag left on can never create a second account, even with a different email or after the first one was removed. |

**What counts as an existing full super user.** Any account, in **any status** (a suspended one
can be reactivated), that has one of these:
- account type `platform_role = 'PLATFORM_SUPER_ADMIN'`;
- an account type whose own global role in `access_role` is active and has
  `grants_all_permissions = true`;
- a PLATFORM account type with a `user_role_assignment` of an active role with
  `grants_all_permissions = true`, where the assignment is active, inside its
  `valid_from`/`valid_until` window, and its `school_id` is empty or equals the user's school.
  This is the same rule the application uses to grant access.

A seeded Super Admin whose email was changed counts as a real administrator.
Check before you start (shows no secrets):

```sql
SELECT u.email, u.platform_role, u.status, r.role_code AS via_assignment
FROM platform_user u
LEFT JOIN user_role_assignment a ON a.user_id = u.id AND a.is_active
LEFT JOIN access_role r ON r.id = a.role_id AND r.is_active AND r.grants_all_permissions
WHERE u.platform_role = 'PLATFORM_SUPER_ADMIN' OR r.id IS NOT NULL;
```

If two servers start at the same time, a database lock makes only one of them create the
account. If the database reports an error, nothing is saved, and the log shows only
`Super Admin bootstrap FAILED and was rolled back`, the error class, the SQLState and a
`bootstrapAttempt` id. Database error details are left out on purpose, because they can
contain the password hash. Use the time and SQLState to find the error in the database
server's log.

### Steps

1. Generate a strong password in your password manager.
2. On **one** server, set these values through your secret store or deployment environment.
   Do not put them in a file committed to git:
   ```
   VIDYA_BOOTSTRAP_SUPER_ADMIN_ENABLED=true
   VIDYA_BOOTSTRAP_SUPER_ADMIN_EMAIL=<real admin's email>
   VIDYA_BOOTSTRAP_SUPER_ADMIN_PASSWORD=<from the password manager>
   ```
3. Start the application. The log must show:
   `[Security] Super Admin bootstrap CREATED account [<email>] (<user code>) ...`
   If it shows `REFUSED`, the log line explains why. Nothing was created.
4. **Remove all three variables immediately** and restart. If the flag is forgotten, the
   startup log says `already completed ... Turn the flag off` and nothing happens.
5. Sign in as the new admin and confirm it works.
6. Suspend (section 4) or rotate (section 5) `superuser@vidya.io` and `admin@vidya.io`.

The password is stored only as a BCrypt hash and is never logged. Until the planned
"must change password on first login" feature exists, treat the bootstrap password as the
admin's real password and keep it only in the password manager.

## 7. End sessions after suspending or rotating

`<email>` below is the affected account.

```sql
UPDATE user_session
SET status = 'REVOKED', ended_at = NOW(), end_reason = 'CREDENTIAL_ROTATION'
WHERE status = 'ACTIVE'
  AND user_id = (SELECT id FROM platform_user WHERE email = '<email>');

UPDATE refresh_token
SET revoked = TRUE, revoked_at = NOW()
WHERE revoked = FALSE
  AND user_id = (SELECT id FROM platform_user WHERE email = '<email>');
```

API tokens and web sessions check `user_session` on every request, so the account is signed
out immediately.

## 8. After the change

- Restart the application and confirm this line in the log:
  `Default-credential check passed: no account uses a published credential`.
  Alternatively, every remaining listed account must be one you deliberately left `SUSPENDED`.
  Suspended accounts are still listed (with status `SUSPENDED`) because their credentials are
  still public. Rotate them too if you want the log to be completely clean.
- Review `login_history` for any sign-ins to these accounts that you don't recognise.
