/**
 * First-party X (Twitter) API v2 tools for PockoBots connectors.
 *
 * Uses the owner's official X API v2 Bearer Token (kept privately in connector env
 * and automatically redacted from all responses). Provides search, post lookup,
 * creator recent-post metrics, and 10x+ outlier detection.
 */

export type XToolSpec = {
  name: string;
  description: string;
  inputSchema: Record<string, unknown>;
};

const X_API_BASE = "https://api.x.com/2";

export const X_API_TOOLS: XToolSpec[] = [
  {
    name: "x_search_posts",
    description: "Search recent X (Twitter) posts by keyword, query, creator username, and optional ISO-8601 date range. Returns post URLs, text, author, timestamps, and official view counts (impression_count) plus likes/reposts/replies/bookmarks.",
    inputSchema: {
      type: "object",
      properties: {
        query: { type: "string", description: "X API v2 search query (keywords, phrases, hashtags, operators)." },
        username: { type: "string", description: "Optional creator handle without @ (adds from:username)." },
        start_time: { type: "string", description: "Optional ISO-8601 start timestamp (e.g. 2026-12-01T00:00:00Z)." },
        end_time: { type: "string", description: "Optional ISO-8601 end timestamp." },
        max_results: { type: "integer", description: "Number of posts to fetch (10 to 100, default 20)." },
      },
      required: ["query"],
    },
  },
  {
    name: "x_get_post",
    description: "Retrieve a single X post by tweet ID or full x.com/twitter.com URL, including content, URL, author, and official view count (impression_count).",
    inputSchema: {
      type: "object",
      properties: {
        id_or_url: { type: "string", description: "Numeric post ID or full x.com / twitter.com status URL." },
      },
      required: ["id_or_url"],
    },
  },
  {
    name: "x_user_recent_posts",
    description: "Inspect a creator's profile and recent X posts, compute their average and median view counts, and return each post's multiplier vs average.",
    inputSchema: {
      type: "object",
      properties: {
        username: { type: "string", description: "Creator handle (with or without leading @)." },
        max_results: { type: "integer", description: "Number of recent posts to inspect (5 to 100, default 30)." },
        exclude_replies: { type: "boolean", description: "Exclude replies (default true)." },
        exclude_retweets: { type: "boolean", description: "Exclude reposts/retweets (default true)." },
      },
      required: ["username"],
    },
  },
  {
    name: "x_find_outliers",
    description: "Fetch a creator's recent X posts, calculate their average view count, and return posts performing at or above min_multiplier times the average (default 10x) along with URLs, text, views, and multipliers.",
    inputSchema: {
      type: "object",
      properties: {
        username: { type: "string", description: "Creator handle (with or without leading @)." },
        min_multiplier: { type: "number", description: "Minimum multiple of average views to count as an outlier (default 10)." },
        max_results: { type: "integer", description: "Number of recent posts to sample for baseline average (10 to 100, default 50)." },
      },
      required: ["username"],
    },
  },
];

function cleanHandle(raw: unknown): string {
  const handle = String(raw ?? "").trim().replace(/^@+/, "");
  if (!/^[A-Za-z0-9_]{1,30}$/.test(handle)) throw Error("Enter a valid X username (letters, numbers, underscore)");
  return handle;
}

function parsePostId(raw: unknown): string {
  const value = String(raw ?? "").trim();
  const urlMatch = value.match(/(?:x\.com|twitter\.com)\/[^/]+\/status\/(\d{5,25})/i);
  const id = urlMatch?.[1] || value;
  if (!/^\d{5,25}$/.test(id)) throw Error("Enter a valid X post ID or status URL");
  return id;
}

function clampInt(raw: unknown, fallback: number, min: number, max: number): number {
  const n = Number(raw);
  if (!Number.isFinite(n)) return fallback;
  return Math.max(min, Math.min(max, Math.round(n)));
}

function normalizePost(tweet: any, usersById: Map<string, any>) {
  const author = usersById.get(tweet.author_id);
  const username = author?.username || "i";
  const metrics = tweet.public_metrics || {};
  const views = typeof metrics.impression_count === "number" ? metrics.impression_count : null;
  return {
    id: String(tweet.id),
    url: `https://x.com/${username}/status/${tweet.id}`,
    author_id: tweet.author_id || "",
    author_username: author?.username || "",
    author_name: author?.name || "",
    created_at: tweet.created_at || "",
    text: String(tweet.text || ""),
    views,
    likes: metrics.like_count ?? 0,
    reposts: metrics.retweet_count ?? 0,
    replies: metrics.reply_count ?? 0,
    quotes: metrics.quote_count ?? 0,
    bookmarks: metrics.bookmark_count ?? 0,
  };
}

function computeViewStats(posts: ReturnType<typeof normalizePost>[]) {
  const withViews = posts.map(p => p.views).filter((v): v is number => typeof v === "number" && v >= 0);
  if (!withViews.length) return { count_with_views: 0, average_views: 0, median_views: 0 };
  const sorted = [...withViews].sort((a, b) => a - b);
  const sum = withViews.reduce((acc, v) => acc + v, 0);
  const mid = Math.floor(sorted.length / 2);
  const median = sorted.length % 2 ? sorted[mid]! : Math.round((sorted[mid - 1]! + sorted[mid]!) / 2);
  return { count_with_views: withViews.length, average_views: Math.round(sum / withViews.length), median_views: median };
}

async function xGet(path: string, bearerToken: string, fetchImpl: typeof fetch, signal?: AbortSignal) {
  if (!bearerToken.trim()) throw Error("X API Bearer Token is missing. Configure X (Twitter) API in Marketplace.");
  const response = await fetchImpl(X_API_BASE + path, {
    headers: { Authorization: `Bearer ${bearerToken.trim()}`, Accept: "application/json" },
    signal: signal ? AbortSignal.any([signal, AbortSignal.timeout(25000)]) : AbortSignal.timeout(25000),
  });
  const body: any = await response.json().catch(() => ({}));
  if (!response.ok) {
    const detail = body?.detail || body?.title || body?.errors?.[0]?.message || `HTTP ${response.status}`;
    if (response.status === 401) throw Error("X API rejected the Bearer Token (401). Check your token in Marketplace.");
    if (response.status === 403) throw Error(`X API access denied (403): ${detail}. Note: X API v2 search/timeline endpoints require Basic or Pay-Per-Use tier.`);
    if (response.status === 429) throw Error("X API rate limit reached (429). Wait and retry later.");
    throw Error(`X API error (${response.status}): ${detail}`);
  }
  return body;
}

export async function callXApiTool(
  tool: string,
  args: Record<string, unknown>,
  bearerToken: string,
  signal?: AbortSignal,
  fetchImpl: typeof fetch = fetch,
): Promise<Record<string, unknown>> {
  const tweetParams = "tweet.fields=created_at,public_metrics,author_id&expansions=author_id&user.fields=username,name,public_metrics";

  if (tool === "x_search_posts") {
    let q = String(args.query ?? "").trim();
    if (!q) throw Error("Enter a search query");
    if (args.username) {
      const handle = cleanHandle(args.username);
      if (!q.toLowerCase().includes(`from:${handle.toLowerCase()}`)) q = `${q} from:${handle}`;
    }
    const maxResults = clampInt(args.max_results, 20, 10, 100);
    const params = new URLSearchParams({ query: q, max_results: String(maxResults), "tweet.fields": "created_at,public_metrics,author_id", expansions: "author_id", "user.fields": "username,name,public_metrics" });
    if (typeof args.start_time === "string" && args.start_time.trim()) params.set("start_time", args.start_time.trim());
    if (typeof args.end_time === "string" && args.end_time.trim()) params.set("end_time", args.end_time.trim());
    const data = await xGet(`/tweets/search/recent?${params.toString()}`, bearerToken, fetchImpl, signal);
    const users = new Map<string, any>((data?.includes?.users || []).map((u: any) => [u.id, u]));
    const posts = (data?.data || []).map((t: any) => normalizePost(t, users));
    return { query: q, count: posts.length, stats: computeViewStats(posts), posts };
  }

  if (tool === "x_get_post") {
    const id = parsePostId(args.id_or_url);
    const data = await xGet(`/tweets/${id}?${tweetParams}`, bearerToken, fetchImpl, signal);
    if (!data?.data) throw Error("Post not found");
    const users = new Map<string, any>((data?.includes?.users || []).map((u: any) => [u.id, u]));
    return { post: normalizePost(data.data, users) };
  }

  if (tool === "x_user_recent_posts" || tool === "x_find_outliers") {
    const handle = cleanHandle(args.username);
    const userRes = await xGet(`/users/by/username/${encodeURIComponent(handle)}?user.fields=name,username,description,public_metrics`, bearerToken, fetchImpl, signal);
    const user = userRes?.data;
    if (!user?.id) throw Error(`X user @${handle} not found`);
    const maxResults = clampInt(args.max_results, tool === "x_find_outliers" ? 50 : 30, 5, 100);
    const excludes: string[] = [];
    if (args.exclude_replies !== false) excludes.push("replies");
    if (args.exclude_retweets !== false) excludes.push("retweets");
    const params = new URLSearchParams({ max_results: String(maxResults), "tweet.fields": "created_at,public_metrics,author_id" });
    if (excludes.length) params.set("exclude", excludes.join(","));
    const timeline = await xGet(`/users/${encodeURIComponent(user.id)}/tweets?${params.toString()}`, bearerToken, fetchImpl, signal);
    const users = new Map<string, any>([[user.id, user]]);
    const posts = (timeline?.data || []).map((t: any) => normalizePost(t, users));
    const stats = computeViewStats(posts);
    const scored = posts.map((post: ReturnType<typeof normalizePost>) => ({
      ...post,
      view_multiplier: stats.average_views > 0 && typeof post.views === "number"
        ? Number((post.views / stats.average_views).toFixed(2))
        : null,
    }));
    if (tool === "x_find_outliers") {
      const minMultiplier = Math.max(1, Number(args.min_multiplier) || 10);
      const outliers = scored
        .filter((p: any) => typeof p.view_multiplier === "number" && p.view_multiplier >= minMultiplier)
        .sort((a: any, b: any) => (b.view_multiplier ?? 0) - (a.view_multiplier ?? 0));
      return {
        user: { id: user.id, username: user.username, name: user.name, followers: user.public_metrics?.followers_count ?? null },
        sampled_posts: scored.length,
        min_multiplier: minMultiplier,
        stats,
        outlier_count: outliers.length,
        outliers,
      };
    }
    return {
      user: { id: user.id, username: user.username, name: user.name, followers: user.public_metrics?.followers_count ?? null },
      count: scored.length,
      stats,
      posts: scored,
    };
  }

  throw Error(`Unknown X API tool: ${tool}`);
}
