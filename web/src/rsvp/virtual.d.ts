// vite.config.ts `rsvpCatalogs()`: one locale's `rsvp.*` messages.
declare module 'virtual:rsvp-catalog/*' {
  const messages: Record<string, string>;
  export default messages;
}
