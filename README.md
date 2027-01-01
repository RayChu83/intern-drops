Many students at Hunter College have trouble finding internships, not due to a lack of qualifications, but because they are unsure where to search or often aren’t consistent with applying.

I myself am credible as that’s exactly how I felt my first year. In the present as a second year, I’ve landed an internship at Amazon early on in the recruitment cycle. The difference is in the number of applications I’ve sent out, drawing upon many scattered sources from instagram posts, niche GitHub repositories and many job boards.

The goal of this project is to build an event driven system backed by a message queue where job posting updates from GitHub, Instagram stories are processed and sends emails to students at Hunter College notifying them a new job posting of their interests was just made.

Combination of strict job filters and taste profiles to personalize job recommendations. Incorporate a swipe-left-right to determine certain job listings and interests. These get transformed to a vector as their taste profile where we allow for vector based personalization.

Note. Hold off on Instagram stories as there is no straight forward path on implementation. For now GitHub repositories for jobs can be sufficient.

## Local database

The app uses the Postgres in `compose.yaml` (with pgvector), on `127.0.0.1:5433`. Start it from `back-end/` before the back-end or the worker:

```sh
docker compose up -d
```

To run SQL on it:

```sh
docker compose exec postgres psql -U myuser -d mydatabase
```

## GET /jobs

Returns up to 25 open jobs that match your filters, newest first. All parameters are optional.

| Parameter | Accepted values |
| --- | --- |
| `categories` | `SOFTWARE`, `AI_ML_DATA`, `HARDWARE`, `PRODUCT`, `QUANT`, `OTHER` |
| `areas` | A state code such as `NY` or `CA` (all 50), `DC`, `PR`, `VI`, `US`, `REMOTE` or `OTHER` (outside the US) |
| `degrees` | `ASSOCIATES`, `BACHELORS`, `MASTERS`, `MBA`, `PHD`, `OTHER` |
| `terms` | `Spring`, `Summer`, `Fall` or `Winter` and a year, such as `Summer 2027` |
| `after` | The `id` of the last job you got, to get the next 25 |

Give several values as `areas=NY,REMOTE` or `areas=NY&areas=REMOTE`.

```sh
curl 'http://localhost:8080/jobs?categories=SOFTWARE&areas=NY,REMOTE&degrees=BACHELORS&terms=Summer+2027'
```

The rules for matching are:

- A job needs one of the values in each field you filter on.
- Leave a field out, or send it empty, to not filter on it. `/jobs` alone returns the newest 25 jobs.
- A job that does not state something still passes that filter. This covers no areas, no degrees, no term (or `N/A`) and the category `OTHER`. A location spelling that is not recognized gives the job no areas, and the degree `Incomplete` counts as no degree.
- The newest jobs come first. Jobs with no posting date come last.
- A job leaves the results when the job list marks it closed, and comes back if it reopens. A job that is removed from the list altogether stays. Either way, the job is gone for good once it is [evicted](#old-jobs).

Each job is tagged with what its locations say: `Chicago, IL` is `IL`, `NYC` is `NY`, `San Jose, CA` is `CA`, `United States` is `US` and US remote is `REMOTE`. There are no city or metro tags. `United States` is dropped when the job also lists a US place or US remote. A search also matches wider jobs:

| You pick | Jobs with these tags match |
| --- | --- |
| A state, `DC`, `PR` or `VI` | Your pick and `US` |
| `REMOTE` | `REMOTE` and `US` |
| `US` | `US`, every state, `DC`, `PR`, `VI` and `REMOTE` |
| `OTHER` | `OTHER` |

A bad value or an unknown parameter gets a `400` that says what was wrong.

Some codes are both a state and a country, such as `CA`, `DE` and `IN`. The rules use the rest of the location to decide:

| Location | Tag | Reason |
| --- | --- | --- |
| `San Francisco, CA, US` | `CA` | It names the US |
| `Toronto, ON, CA` | `OTHER` | `ON` is a Canadian province |
| `Berlin, DE` | `OTHER` | Berlin is a known city in Germany |
| `Wilmington, DE` | `DE` | No known city in Germany has this name |
| `Richmond, CA` | None | California and Canada both have a Richmond |

The known cities are in `foreign-cities.tsv`, which covers cities of about 15,000 people or more. A smaller foreign town written as `Town, DE` still gets the state. The list is built by `scripts/foreign_cities.py` from [GeoNames](https://www.geonames.org/) data, licensed under [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/).

The areas come from the rules in `Areas.java`. The back-end logs each location it cannot read when it first saves or retags a job. If a later listing for the same job has a location it can read, that location replaces the unreadable one. When the back-end starts, it reads every saved job's locations again. After you change the rules, restart it with the new code.

Degrees for jobs saved earlier are filled in when the back-end next downloads the job list. It does so on its first run after a restart.

## Old jobs

The back-end evicts jobs, deleting them from the `jobs` table, 7 days after it queued them. It does this when it starts and every 24 hours after that. A job that has not been queued is never evicted.

The links of evicted jobs stay in the `seen_links` table, so an evicted job is never saved or queued again, even if it is still on the job list or reopens.

## Users

A user can only be created, read or changed by someone who proves they can read its inbox. They get a 6-digit code by email and trade it for a pass that works for 30 minutes. Nothing limits how often codes are requested yet, so the API listens on `127.0.0.1` only. Do not put it online.

| Request | Body | Response |
| --- | --- | --- |
| `POST /email-codes` | `{"email":"a@b.com"}` | `201` with the `id` of the request, `400` if Resend rejects the address, or `502` if the code could not be emailed |
| `POST /email-codes/{id}/check` | `{"code":"012345"}` | `200` with the `pass` and the stored `user` (`null` for a new email), `400` with `triesLeft` for a wrong code, or `410` if the code no longer works |
| `POST /users` with the pass | A user | `201` with the stored user, or `409` if the email is taken |
| `PATCH /users` with the pass | Any of `paused`, `instantAlerts`, `preferences` | `200` with the stored user, or `404` |

```sh
curl -X POST http://127.0.0.1:8080/users -H "Authorization: Bearer $PASS" -H 'Content-Type: application/json' -d '{
  "preferences":{"categories":["SOFTWARE"],"areas":["NY","REMOTE"],"terms":["Summer 2027"],
  "degrees":["BACHELORS"],"companySizes":["LARGE","MID","EARLY"],"graduationDate":"2028-05"}}'
```

- A code works once, for 10 minutes and for 5 tries. Restarting the back-end cancels the codes that are still open, but not the passes. Expired codes and passes are deleted when the back-end starts and every 24 hours after that.
- The email always comes from the pass. An email in the body or the address is ignored. Without a valid pass the answer is `401`.
- Emails go out through [Resend](https://resend.com). Put `RESEND_API_KEY=...`, without quotes, in a `.env` file in the folder you start the back-end from. Without it the back-end logs a warning when it starts, and no code can be emailed. Until `resend.from` uses a domain you have verified, Resend only delivers to the inbox of your own Resend account.
- `categories` needs at least one `/jobs` category other than `OTHER`.
- `areas`, `terms` and `degrees` take the same values as `/jobs`. An empty list means no filter.
- `companySizes` takes `LARGE`, `MID` or `EARLY`. It and `instantAlerts` are stored, but nothing uses them yet.
- All five lists must be present. `graduationDate` is `YYYY-MM` or `null`.
- `paused` and `instantAlerts` default to `false`. A `PATCH` that sends `preferences` replaces all of it.
- A bad request gets a `400` whose `field` names the bad input.

## Scraping worker

The worker takes job ids from the queue and saves a description from each job's `apply_url`. It tries these steps in order and stops at the first one that finds a description. The `description_source` column says which one did.

| Step | `description_source` |
| --- | --- |
| Greenhouse API, for `greenhouse.io` links | `greenhouse` |
| Rippling API, for `rippling.com` job links. A job the API does not have moves on to the next step. A refusal stops with `none` | `rippling` |
| JobPosting data in the page (JSON-LD, then microdata) | `labeled` |
| Text of the page | `page_text` |
| The same two checks after rendering the page in headless Chromium, also used when the download times out or gets a server error | `browser` |
| Nothing found, so the description is null | `none` |

### Vectors

The worker gives a vector (1,024 numbers that stand for the job's text) to each job that came through the queue. Older jobs get none. It needs [Ollama](https://ollama.com) running with the model:

```sh
ollama pull qwen3-embedding:0.6b
```

A loop runs every minute. Each run takes up to 100 jobs, newest first. If Ollama is down, jobs wait and are tried again.

If Ollama fails on the text of one job, that job is tried again after 1, 2, 4, and 8 minutes. After the fifth failure the worker gives up on it, unless a new description arrives.

To count the jobs still waiting:

```sql
SELECT count(*) FROM jobs WHERE embedding_requested_at IS NOT NULL AND embedding IS NULL AND embedding_attempts < 5;
```

To list the jobs the worker gave up on:

```sql
SELECT id, title, company FROM jobs WHERE embedding_attempts >= 5;
```

To remake all vectors, for example after changing `worker.embedding.model`, clear them. The running worker makes them again, and also retries the jobs it gave up on:

```sql
UPDATE jobs SET embedding = NULL, embedding_model = NULL, embedding_attempts = 0, embedding_retry_at = NULL
WHERE embedding_requested_at IS NOT NULL;
```

### Install the browser

The worker does not start without Chromium. Install it once on each machine, and again after you change the Playwright version in `pom.xml`:

```sh
./mvnw compile exec:java -Dexec.mainClass=com.microsoft.playwright.CLI -Dexec.args="install chromium"
```

On Linux, use `install --with-deps chromium` to also install the system libraries that Chromium needs. This asks for root access.

### Re-run old jobs

The worker skips jobs that have `enriched_at` set. A job that keeps failing ends up in the dead-letter queue with `enriched_at` empty and `failed_at` set to its last attempt. You can only re-run jobs that have not been [evicted](#old-jobs). To try both the failed jobs and the jobs without a description again:

1. Stop any older version of the worker and start this one. It adds the columns used below.
2. Check how many jobs you are about to re-run:

   ```sql
   SELECT count(*) FROM jobs
   WHERE (enriched_at IS NOT NULL AND description IS NULL)
      OR (enriched_at IS NULL AND failed_at < now() - interval '1 day');
   ```

3. Reset them:

   ```sql
   UPDATE jobs SET enriched_at = NULL, description_source = NULL, queued_at = NULL, failed_at = NULL
   WHERE (enriched_at IS NOT NULL AND description IS NULL)
      OR (enriched_at IS NULL AND failed_at < now() - interval '1 day');
   ```

   Retries are at most an hour apart, so a job whose last attempt was over a day ago has been given up on.

The back-end sends every job without a `queued_at` to the queue on its next run, at most 15 minutes later, so it must be running. Do not send the ids yourself as well, or each job is queued twice.
