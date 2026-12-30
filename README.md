Many students at Hunter College have trouble finding internships, not due to a lack of qualifications, but because they are unsure where to search or often aren’t consistent with applying.

I myself am credible as that’s exactly how I felt my first year. In the present as a second year, I’ve landed an internship at Amazon early on in the recruitment cycle. The difference is in the number of applications I’ve sent out, drawing upon many scattered sources from instagram posts, niche GitHub repositories and many job boards.

The goal of this project is to build an event driven system backed by a message queue where job posting updates from GitHub, Instagram stories are processed and sends emails to students at Hunter College notifying them a new job posting of their interests was just made.

Combination of strict job filters and taste profiles to personalize job recommendations. Incorporate a swipe-left-right to determine certain job listings and interests. These get transformed to a vector as their taste profile where we allow for vector based personalization.

Note. Hold off on Instagram stories as there is no straight forward path on implementation. For now GitHub repositories for jobs can be sufficient.

## QUERY /jobs

Returns the 25 most recently posted jobs that match your filters. It uses the HTTP `QUERY` method with a JSON body.

| Field | Accepted values |
| --- | --- |
| `categories` | `SOFTWARE`, `AI_ML_DATA`, `HARDWARE`, `PRODUCT`, `QUANT`, `OTHER` |
| `areas` | `NYC`, `SF_BAY`, `SEATTLE`, `BOSTON`, `LOS_ANGELES`, `OTHER_US`, `REMOTE_US`, `OUTSIDE_US` |
| `degrees` | `ASSOCIATES`, `BACHELORS`, `MASTERS`, `MBA`, `PHD`, `OTHER` |
| `terms` | `Spring`, `Summer`, `Fall` or `Winter` and a year, such as `Summer 2027` |

```sh
curl -X QUERY http://localhost:8080/jobs \
  -H 'Content-Type: application/json' \
  -d '{"categories": ["SOFTWARE"], "areas": ["NYC", "REMOTE_US"], "degrees": ["BACHELORS"], "terms": ["Summer 2027"]}'
```

The rules for matching are:

- A job needs one of the values in each field you filter on.
- Leave a field out, or send it empty, to not filter on it. `{}` returns the newest 25 jobs.
- A job that does not state something still passes that filter. This covers no areas, no degrees, no term (or `N/A`) and the category `OTHER`. A location spelling that is not recognized gives the job no areas, and the degree `Incomplete` counts as no degree.
- The newest jobs come first. Jobs with no posting date come last.
- Saved jobs stay in the results after the posting closes.

A bad value or an unknown field gets a `400` that says what was wrong.

The areas come from the tables in `Areas.java`. Saved jobs keep the areas they were given. After you change the tables, run `UPDATE jobs SET areas = NULL` and the back-end fills them in again on its next run.

Degrees for jobs saved earlier are filled in when the back-end next downloads the job list. It does so on its first run after a restart.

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

### Install the browser

The worker does not start without Chromium. Install it once on each machine, and again after you change the Playwright version in `pom.xml`:

```sh
./mvnw compile exec:java -Dexec.mainClass=com.microsoft.playwright.CLI -Dexec.args="install chromium"
```

On Linux, use `install --with-deps chromium` to also install the system libraries that Chromium needs. This asks for root access.

### Re-run old jobs

The worker skips jobs that have `enriched_at` set. A job that keeps failing ends up in the dead-letter queue with `enriched_at` empty and `failed_at` set to its last attempt. To try both the failed jobs and the jobs without a description again:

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
