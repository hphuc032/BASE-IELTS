const uuid = "[0-9a-fA-F]{8}-(?:[0-9a-fA-F]{4}-){3}[0-9a-fA-F]{12}";
const slug = "[a-z0-9]+(?:-[a-z0-9]+)*";
const tenant = "(?:reading|exercises)";
const collection = "(?:courses|levels|lessons)";
const rule = (path, ...methods) => [new RegExp("^/api/v1" + path + "$", "u"), methods];

const protectedRoutes = [
  rule("/auth/csrf", "GET"),
  rule("/auth/(?:login|logout|register|resend-verification|verify-email)", "POST"),
  rule("/users/me", "GET", "PATCH"),
  rule("/teacher/(?:courses|courses/" + uuid + "/levels|levels/" + uuid + "/lessons)", "GET", "POST"),
  rule("/teacher/" + collection + "/" + uuid, "GET", "PATCH"),
  rule("/teacher/" + collection + "/" + uuid + "/status", "POST"),
  rule("/teacher/" + tenant, "GET", "POST"),
  rule("/teacher/" + tenant + "/" + uuid + "/drafts", "POST"),
  rule("/teacher/" + tenant + "/" + uuid + "/drafts/" + uuid, "GET", "PUT"),
  rule("/teacher/" + tenant + "/" + uuid + "/drafts/" + uuid + "/preview", "GET"),
  rule("/teacher/reading/" + uuid + "/editions/" + uuid, "GET"),
  rule("/teacher/reading/" + uuid + "/placement", "PUT"),
  rule("/teacher/" + tenant + "/" + uuid + "/drafts/" + uuid + "/publish", "POST"),
  rule("/teacher/" + tenant + "/" + uuid + "/(?:withdraw|archive)", "POST"),
  rule("/teacher/" + tenant + "/" + uuid + "/publications", "GET"),
];

const publicFixtureRoutes = [
  rule("/public/courses", "GET"),
  rule("/public/courses/" + uuid + "/levels", "GET"),
  rule("/public/levels/" + uuid + "/lessons", "GET"),
  rule("/public/lessons/" + uuid, "GET"),
  rule("/(?:reading|exercises)", "GET"),
  rule("/(?:reading|exercises)/(?:" + uuid + "|slug/" + slug + ")", "GET"),
  rule("/reading/" + uuid + "/exercises", "GET"),
];

export function findRoute(path, fixture) {
  const staff = protectedRoutes.find(([pattern]) => pattern.test(path));
  if (staff) return { methods: staff[1], publicFixture: false };
  const projection = fixture && publicFixtureRoutes.find(([pattern]) => pattern.test(path));
  return projection ? { methods: projection[1], publicFixture: true } : null;
}
