# Public website analytics and SEO

## Activation

1. The current production website is `https://shvya-ai.in`. The live site already uses the Shvya Website GA4 property (property `514335326`), stream `13047785975`, Measurement ID `G-LE6XQSCB67`. Reuse this stream to preserve reporting history; do not activate the duplicate property created during the 2026-12-13 setup attempt (`569455323`, `G-3CWTSTCSMN`).
2. The deploy workflow writes the public Measurement ID to the production web `.env` as `GOOGLE_ANALYTICS_ID`. Never use an API secret. The public marketing base includes the tag; dashboards and private workspaces do not. GA collection starts only after explicit visitor consent.
3. Disable ALL enhanced measurement (including browser-history pageviews, site search, forms, outbound clicks, downloads and videos) in the GA4 web stream to avoid duplicate custom events and unintended form data collection. Audit any other installed Google tags before activation.
4. Search Console property `sc-domain:shvya-ai.in` is verified in the currently signed-in Google account, and `https://shvya-ai.in/sitemap.xml` was submitted successfully. The live domain currently serves the site successfully; DNS dashboard indicators should not be treated as proof that the website is down.
5. Link the verified Search Console property to the GA4 web stream in GA4 Admin product links when both properties are accessible under the same Google account. The current Analytics account does not list the Search Console property as one it manages, so this cross-product link is pending access/account alignment. Configure internal traffic before activating its exclusion filter; use test mode first.
6. Mark `generate_lead` as a key event. Count once per event. It represents a saved demo request, not a confirmed appointment. Never mark CTA clicks or form submits as completed leads.
7. Set appropriate retention and access roles in GA4 Admin. Check the cookie/privacy policies against the activated collection configuration.

## Events

| Event | Meaning |
| --- | --- |
| page_view | Public page visit after analytics permission |
| article_view | Published blog article (.blog-article-heading), excluding generic/legal article elements |
| demo_click | Link to the demo request page |
| demo_form_submit | Form submission attempt; validation may still fail |
| generate_lead | Server-rendered saved request confirmation; deduplicated per reference per browser session |
| whatsapp_click / phone_click / email_click | Contact action, without recipient or message text |
| outbound_click | External HTTP link; no target URL or domain is sent |
| content_scroll | 50% or 90% of scrollable page reached |

No Google script loads before explicit permission. Preferences can be reopened and collection disabled. Query strings, fragments, form values and booking references are not sent by the custom events. Referrers are limited to allowlisted search-engine origins; other referrers are omitted. Query stripping also removes automatic UTM campaign attribution; do not expect campaign-level reporting until a reviewed attribution design is added. Local browser storage keeps preferences and conversion deduplication markers. This does not replace the existing blog view counter.

## SEO coverage

Public pages use page-specific descriptions and social metadata. Documentation article descriptions come from their curated summaries, and their structured data includes the canonical article URL and visible breadcrumb hierarchy. Documentation search results use `noindex, follow`. Blog indexes/categories declare CollectionPage and BreadcrumbList data; filtered search pages remain noindex and omit collection schema. Pages without an editorial social image use the existing SHVYA logo with a summary card. Article-specific images, canonical overrides and preview protections take precedence.

The marketing base supplies a canonical URL from the configured origin, robots directives and social metadata. Blog pages retain their own canonical, Article/Breadcrumb structured data, previews and noindex behavior. The dynamic `/sitemap.xml` includes public marketing pages, every curated documentation article, blog categories with indexable published content, and every published, indexable, self-canonical blog article. Drafts, unpublished articles, noindex articles and alternate canonical article URLs are excluded. Publishing an article adds its URL automatically; `lastmod` uses the live content update time, not visitor counts or sitemap request time. Large blog inventories use a sitemap index.

At the site owner’s request, `/robots.txt` blocks `/contact-us`, `/privacy-policy`, `/terms-conditions`, `/faq` and `search` query variants, alongside existing private operational areas. Blocked legal pages are excluded from the sitemap. These exclusions reduce crawling; they do not improve rankings or guarantee removal from search results. The blog’s actual `q` search URLs remain crawlable so Google can read their `noindex` directive. Public blogs, documentation and static assets remain crawlable. Robots is not access control. Both crawler endpoints request cache revalidation; purge any edge cache that overrides origin headers after deployment. Search Console verification supports both DNS and HTML ownership methods.

## Release verification

- Confirm one canonical per page on home, pricing, features and a blog article.
- Confirm robots and sitemap return 200 and published URLs use the HTTPS canonical host.
- With clean storage, confirm no Google Analytics/Tag Manager requests before permission, or after decline. Existing Google Fonts and infrastructure resources are separate from GA4.
- Accept analytics and check GA4 Realtime / Tag Assistant for one page_view.
- Submit an invalid demo form: no generate_lead. Save a valid request: one generate_lead. Reload confirmation: no duplicate within the same session.
- Check outgoing payloads contain no names, email addresses, phone numbers, form text, URL query strings or reference IDs.
- Confirm private dashboard pages and draft previews load no marketing tag.
- Inspect key pages in Search Console and review Page indexing, Core Web Vitals and Search performance. Indexing and rankings are not guaranteed by configuration.

## Privacy hardening and signup

The existing SHVYA stream `G-LE6XQSCB67` (property 514335326, stream 13047785975) is already installed on the live `.in` website and should remain the production stream. The new property created during the 2026-12-13 setup attempt (`569455323`, `G-3CWTSTCSMN`) is a duplicate and should not replace the established stream. Host allowlisting and DEBUG=False are both required. Resolved public route names are allowlisted; authenticated users, dedicated CRM/superadmin cookies and previews are excluded. Stale dedicated cookies also suppress collection conservatively. Default Django anonymous sessions remain eligible so saved demo and signup receipts work.

`sign_up` fires only on the one-use public `/signup/complete/` receipt generated after the account transaction succeeds; it means account created, not email verified. No analytics is installed on login or email-verification pages. Direct visits/reloads without a receipt redirect to login. Mark `sign_up` and `generate_lead` as key events (once per event). Contact/demo enquiries use the existing booking form; there is no separate public contact-submission endpoint. Contact CTA clicks remain engagement, never completed leads.

Privacy signals (DNT/GPC) suppress collection, including previously stored consent. Storage access exceptions do not break the page. Withdrawal expires this deployment's GA cookies and propagates to other open tabs. GA cookies have a 90-day lifetime with renewal disabled. All enhanced measurement must stay off: custom pageviews alone do not disable automatic history/search/form collection. Titles are a fixed public label; use sanitized page paths to identify content. No UTM query attribution is collected.

Search Console domain ownership and sitemap submission for `shvya-ai.in` were confirmed on 2026-12-13. Preserve the verification record. PR #693's documentation/blog canonical overrides remain in effect. The `.in` Search Console property still needs to be linked to GA4 after account access is aligned.

Regression commands: `node --test tests/js/marketing-analytics.test.cjs`; `pytest tests/test_marketing_analytics.py apps/accounts/tests/test_signup_verification.py apps/accounts/tests/test_free_signup.py`. PostgreSQL-dependent signup tests must run in CI if local PostgreSQL is unavailable. Deployment must pass the repository CI/Security gates. Activation additionally requires the production environment setting and live network/Realtime verification; a successful code deployment alone does not prove collection.

## Previous Google Admin configuration (2026-10-17)

The Shvya Website property (514335326) uses stream 13047785975 and measurement ID `G-LE6XQSCB67`; this is the stream present on the live `.in` pages. Enhanced measurement is disabled. A duplicate `.in` property (`569455323`, `G-3CWTSTCSMN`) was created during setup on 2026-12-13 but is not installed; do not enable both streams. The verified Search Console property was not visible in GA Admin under the signed-in account context, so the cross-product link remains pending access alignment.
