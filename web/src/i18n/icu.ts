// A minimal ICU MessageFormat subset (ACCESSIBILITY_AND_I18N §4.2), so the scaffold needs no i18n
// dependency before the owner picks one (react-intl is the doc's recommendation; the catalog syntax
// below is standard ICU, so switching is a drop-in change of this file and the provider).
//
// Supported: `{name}`, `{name, number}`, `{name, plural, =0 {…} one {…} other {…}}` with `#`,
// `{name, select, a {…} other {…}}`, nesting, and ICU apostrophe quoting ('{', '}', '#', '').
// `other` is required in plural and select. Not supported (fails loudly): plural offset,
// selectordinal, date/time arguments, rich-text tags.

type Node =
  | { kind: 'text'; value: string }
  | { kind: 'arg'; name: string }
  | { kind: 'number'; name: string }
  | { kind: 'pound' }
  | { kind: 'plural' | 'select'; name: string; options: Map<string, Node[]> };

export type MessageValues = Record<string, string | number>;

class Parser {
  private pos = 0;

  constructor(private readonly src: string) {}

  parse(): Node[] {
    const nodes = this.message(false);
    if (this.pos < this.src.length) this.fail('unexpected "}"');
    return nodes;
  }

  private fail(reason: string): never {
    throw new SyntaxError(`ICU message: ${reason} at ${this.pos} in "${this.src}"`);
  }

  private message(inPlural: boolean): Node[] {
    const nodes: Node[] = [];
    let text = '';
    const flush = () => {
      if (text !== '') nodes.push({ kind: 'text', value: text });
      text = '';
    };
    while (this.pos < this.src.length) {
      const ch = this.src.charAt(this.pos);
      if (ch === "'") {
        text += this.quoted(inPlural);
      } else if (ch === '{') {
        flush();
        nodes.push(this.argument(inPlural));
      } else if (ch === '}') {
        break;
      } else if (ch === '#' && inPlural) {
        flush();
        nodes.push({ kind: 'pound' });
        this.pos++;
      } else {
        text += ch;
        this.pos++;
      }
    }
    flush();
    return nodes;
  }

  /** ICU apostrophe rules: `''` is one quote; `'` before a syntax char quotes up to the next `'`. */
  private quoted(inPlural: boolean): string {
    const next = this.src.charAt(this.pos + 1);
    if (next === "'") {
      this.pos += 2;
      return "'";
    }
    if (next === '{' || next === '}' || (next === '#' && inPlural)) {
      const end = this.src.indexOf("'", this.pos + 1);
      const value = this.src.slice(this.pos + 1, end < 0 ? undefined : end);
      this.pos = end < 0 ? this.src.length : end + 1;
      return value;
    }
    this.pos++;
    return "'";
  }

  private word(): string {
    this.skipSpace();
    const start = this.pos;
    while (this.pos < this.src.length && !/[\s,{}]/.test(this.src.charAt(this.pos))) this.pos++;
    return this.src.slice(start, this.pos);
  }

  private skipSpace(): void {
    while (/\s/.test(this.src.charAt(this.pos))) this.pos++;
  }

  private expect(ch: string): void {
    this.skipSpace();
    if (this.src.charAt(this.pos) !== ch) this.fail(`expected "${ch}"`);
    this.pos++;
  }

  private argument(inPlural: boolean): Node {
    this.pos++; // '{'
    const name = this.word();
    if (name === '') this.fail('missing argument name');
    this.skipSpace();
    if (this.src.charAt(this.pos) === '}') {
      this.pos++;
      return { kind: 'arg', name };
    }
    this.expect(',');
    const type = this.word();
    if (type === 'number') {
      this.skipSpace();
      if (this.src.charAt(this.pos) === ',') this.fail('number styles are not supported');
      this.expect('}');
      return { kind: 'number', name };
    }
    if (type !== 'plural' && type !== 'select') this.fail(`unsupported argument type "${type}"`);
    this.expect(',');
    const options = new Map<string, Node[]>();
    for (;;) {
      this.skipSpace();
      if (this.src.charAt(this.pos) === '}') break;
      const selector = this.word();
      if (selector === '') this.fail('missing selector');
      if (selector.startsWith('offset:')) this.fail('plural offset is not supported');
      this.expect('{');
      options.set(selector, this.message(type === 'plural' || inPlural));
      this.expect('}');
    }
    this.pos++; // '}'
    if (!options.has('other')) this.fail(`${type} needs an "other" option`);
    return { kind: type, name, options };
  }
}

const cache = new Map<string, Node[]>();

export function parseMessage(message: string): Node[] {
  let nodes = cache.get(message);
  if (nodes === undefined) {
    nodes = new Parser(message).parse();
    cache.set(message, nodes);
  }
  return nodes;
}

function render(nodes: Node[], values: MessageValues, locale: string, pluralValue: number | undefined): string {
  let out = '';
  for (const node of nodes) {
    switch (node.kind) {
      case 'text':
        out += node.value;
        break;
      case 'arg': {
        const value = values[node.name];
        out += value === undefined ? `{${node.name}}` : String(value);
        break;
      }
      case 'number': {
        const value = values[node.name];
        out += value === undefined ? `{${node.name}}` : new Intl.NumberFormat(locale).format(Number(value));
        break;
      }
      case 'pound':
        out += pluralValue === undefined ? '#' : new Intl.NumberFormat(locale).format(pluralValue);
        break;
      case 'plural': {
        const n = Number(values[node.name]);
        const branch =
          node.options.get(`=${n}`) ?? node.options.get(new Intl.PluralRules(locale).select(n)) ?? node.options.get('other') ?? [];
        out += render(branch, values, locale, n);
        break;
      }
      case 'select': {
        const branch = node.options.get(String(values[node.name])) ?? node.options.get('other') ?? [];
        out += render(branch, values, locale, pluralValue);
        break;
      }
    }
  }
  return out;
}

/** Formats an ICU message. Plural categories come from `Intl.PluralRules(locale)` (CLDR), e.g. Hebrew `two`. */
export function formatMessage(message: string, values: MessageValues = {}, locale = 'en'): string {
  return render(parseMessage(message), values, locale, undefined);
}
