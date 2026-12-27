//! Small SQL-like filter language for style rules, e.g.
//! `type = 'track' and subtype in ('foot', 'cycle_only') and status is null`.

use anyhow::{Result, anyhow, bail};

#[derive(Clone, Debug, PartialEq)]
pub enum Value {
    Null,
    Num(f64),
    Text(String),
}

impl Value {
    pub fn as_f64(&self) -> Option<f64> {
        match self {
            Value::Num(n) => Some(*n),
            Value::Text(s) => s.trim().parse().ok(),
            Value::Null => None,
        }
    }
    pub fn as_str(&self) -> Option<&str> {
        match self {
            Value::Text(s) => Some(s),
            _ => None,
        }
    }
    fn truthy(&self) -> bool {
        match self {
            Value::Null => false,
            Value::Num(n) => *n != 0.0,
            Value::Text(s) => !s.is_empty(),
        }
    }
}

#[derive(Clone, Debug)]
pub enum Expr {
    Lit(Value),
    Col(usize),
    Not(Box<Expr>),
    And(Box<Expr>, Box<Expr>),
    Or(Box<Expr>, Box<Expr>),
    Cmp(Box<Expr>, Op, Box<Expr>),
    IsNull(Box<Expr>, bool),
    In(Box<Expr>, Vec<Value>, bool),
    Arith(Box<Expr>, char, Box<Expr>),
    /// `length(text)`: number of characters.
    Length(Box<Expr>),
    Contains(Box<Expr>, Box<Expr>),
    /// `if(condition, then, else)`.
    If(Box<Expr>, Box<Expr>, Box<Expr>),
}

#[derive(Clone, Copy, Debug, PartialEq)]
pub enum Op {
    Eq,
    Ne,
    Lt,
    Le,
    Gt,
    Ge,
}

impl Expr {
    /// Parse `src`, resolving identifiers against `columns`. Unknown columns are an
    /// error so that typos in a style fail loudly instead of matching nothing.
    pub fn parse(src: &str, columns: &[String]) -> Result<Expr> {
        let toks = lex(src)?;
        let mut p = Parser { toks, pos: 0, columns };
        let e = p.or()?;
        if p.pos != p.toks.len() {
            bail!("unexpected token {:?} in `{src}`", p.toks[p.pos]);
        }
        Ok(e)
    }

    pub fn eval(&self, row: &[Value]) -> Value {
        let b = |v: bool| Value::Num(v as u8 as f64);
        match self {
            Expr::Lit(v) => v.clone(),
            Expr::Col(i) => row[*i].clone(),
            // NULL stays NULL through NOT, so `not (x = 'a')` and `x != 'a'` agree on NULL.
            Expr::Not(e) => match e.eval(row) {
                Value::Null => Value::Null,
                v => b(!v.truthy()),
            },
            // Three-valued, as in SQL: a definite answer wins over NULL.
            Expr::And(l, r) => match (truth(&l.eval(row)), truth(&r.eval(row))) {
                (Some(false), _) | (_, Some(false)) => b(false),
                (Some(true), Some(true)) => b(true),
                _ => Value::Null,
            },
            Expr::Or(l, r) => match (truth(&l.eval(row)), truth(&r.eval(row))) {
                (Some(true), _) | (_, Some(true)) => b(true),
                (Some(false), Some(false)) => b(false),
                _ => Value::Null,
            },
            Expr::IsNull(e, neg) => b((e.eval(row) == Value::Null) != *neg),
            Expr::In(e, list, neg) => match e.eval(row) {
                Value::Null => Value::Null,
                v => b(list.iter().any(|x| loose_eq(x, &v)) != *neg),
            },
            Expr::Cmp(l, op, r) => {
                let (l, r) = (l.eval(row), r.eval(row));
                if l == Value::Null || r == Value::Null {
                    return Value::Null;
                }
                let ord = match (l.as_f64(), r.as_f64(), &l, &r) {
                    (_, _, Value::Text(a), Value::Text(c)) => a.partial_cmp(c),
                    (Some(a), Some(c), _, _) => a.partial_cmp(&c),
                    _ => None,
                };
                let Some(ord) = ord else { return b(*op == Op::Ne) };
                b(match op {
                    Op::Eq => ord.is_eq(),
                    Op::Ne => ord.is_ne(),
                    Op::Lt => ord.is_lt(),
                    Op::Le => ord.is_le(),
                    Op::Gt => ord.is_gt(),
                    Op::Ge => ord.is_ge(),
                })
            }
            Expr::If(c, a, e) => {
                if c.eval(row).truthy() {
                    a.eval(row)
                } else {
                    e.eval(row)
                }
            }
            Expr::Length(e) => match e.eval(row) {
                Value::Text(s) => Value::Num(s.chars().count() as f64),
                Value::Num(n) => Value::Num(n.to_string().len() as f64),
                Value::Null => Value::Null,
            },
            Expr::Contains(e, part) => match (e.eval(row), part.eval(row)) {
                (Value::Text(s), Value::Text(part)) => b(s.contains(&part)),
                (Value::Null, _) | (_, Value::Null) => Value::Null,
                _ => b(false),
            },
            Expr::Arith(l, op, r) => match (l.eval(row).as_f64(), r.eval(row).as_f64()) {
                (Some(a), Some(c)) => Value::Num(match op {
                    '+' => a + c,
                    '-' => a - c,
                    '*' => a * c,
                    '%' => a.rem_euclid(c),
                    _ => a / c,
                }),
                _ => Value::Null,
            },
        }
    }

    pub fn matches(&self, row: &[Value]) -> bool {
        self.eval(row).truthy()
    }
}

/// A value as a truth value; NULL is unknown.
fn truth(v: &Value) -> Option<bool> {
    if *v == Value::Null { None } else { Some(v.truthy()) }
}

fn loose_eq(a: &Value, b: &Value) -> bool {
    match (a, b) {
        (Value::Text(x), Value::Text(y)) => x == y,
        _ => matches!((a.as_f64(), b.as_f64()), (Some(x), Some(y)) if x == y),
    }
}

#[derive(Clone, Debug, PartialEq)]
enum Tok {
    /// A bare word: a keyword, function or column.
    Ident(String),
    /// A double-quoted name: always a column.
    Col(String),
    Str(String),
    Num(f64),
    Sym(&'static str),
}

fn lex(src: &str) -> Result<Vec<Tok>> {
    let c: Vec<char> = src.chars().collect();
    let (mut i, mut out) = (0, Vec::new());
    while i < c.len() {
        let ch = c[i];
        if ch.is_whitespace() {
            i += 1;
        } else if ch == '\'' || ch == '"' {
            let mut text = String::new();
            i += 1;
            loop {
                match c.get(i) {
                    None => bail!("unterminated string in `{src}`"),
                    // A doubled quote is a literal quote.
                    Some(q) if *q == ch && c.get(i + 1) == Some(&ch) => {
                        text.push(ch);
                        i += 2;
                    }
                    Some(q) if *q == ch => break,
                    Some(q) => {
                        text.push(*q);
                        i += 1;
                    }
                }
            }
            i += 1;
            out.push(if ch == '\'' { Tok::Str(text) } else { Tok::Col(text) });
        } else if ch.is_ascii_digit() || (ch == '.' && c.get(i + 1).is_some_and(|d| d.is_ascii_digit())) {
            let st = i;
            while i < c.len() && (c[i].is_ascii_digit() || c[i] == '.') {
                i += 1;
            }
            out.push(Tok::Num(c[st..i].iter().collect::<String>().parse()?));
        } else if ch.is_alphabetic() || ch == '_' {
            let st = i;
            while i < c.len() && (c[i].is_alphanumeric() || c[i] == '_') {
                i += 1;
            }
            out.push(Tok::Ident(c[st..i].iter().collect()));
        } else {
            let two: String = c[i..(i + 2).min(c.len())].iter().collect();
            let sym = ["<=", ">=", "!=", "<>"].into_iter().find(|s| *s == two);
            let sym = sym.or_else(|| ["=", "<", ">", "(", ")", ",", "+", "-", "*", "/", "%"].into_iter().find(|s| s.starts_with(ch)));
            let sym = sym.ok_or_else(|| anyhow!("unexpected `{ch}` in `{src}`"))?;
            i += sym.len();
            out.push(Tok::Sym(sym));
        }
    }
    Ok(out)
}

struct Parser<'a> {
    toks: Vec<Tok>,
    pos: usize,
    columns: &'a [String],
}

impl Parser<'_> {
    fn kw(&mut self, word: &str) -> bool {
        let hit = matches!(self.toks.get(self.pos), Some(Tok::Ident(s)) if s.eq_ignore_ascii_case(word));
        self.pos += hit as usize;
        hit
    }
    fn sym(&mut self, s: &str) -> bool {
        let hit = matches!(self.toks.get(self.pos), Some(Tok::Sym(t)) if *t == s);
        self.pos += hit as usize;
        hit
    }
    fn or(&mut self) -> Result<Expr> {
        let mut e = self.and()?;
        while self.kw("or") {
            e = Expr::Or(Box::new(e), Box::new(self.and()?));
        }
        Ok(e)
    }
    fn and(&mut self) -> Result<Expr> {
        let mut e = self.not()?;
        while self.kw("and") {
            e = Expr::And(Box::new(e), Box::new(self.not()?));
        }
        Ok(e)
    }
    fn not(&mut self) -> Result<Expr> {
        if self.kw("not") {
            return Ok(Expr::Not(Box::new(self.not()?)));
        }
        self.cmp()
    }
    fn cmp(&mut self) -> Result<Expr> {
        let l = self.sum()?;
        if self.kw("is") {
            let neg = self.kw("not");
            if !self.kw("null") {
                bail!("expected NULL after IS");
            }
            return Ok(Expr::IsNull(Box::new(l), neg));
        }
        let save = self.pos;
        let neg = self.kw("not");
        if self.kw("in") {
            if !self.sym("(") {
                bail!("expected ( after IN");
            }
            let mut list = Vec::new();
            loop {
                match self.toks.get(self.pos) {
                    Some(Tok::Str(s)) => list.push(Value::Text(s.clone())),
                    Some(Tok::Num(n)) => list.push(Value::Num(*n)),
                    t => bail!("bad IN list item {t:?}"),
                }
                self.pos += 1;
                if !self.sym(",") {
                    break;
                }
            }
            if !self.sym(")") {
                bail!("expected ) after IN list");
            }
            return Ok(Expr::In(Box::new(l), list, neg));
        }
        self.pos = save;
        for (s, op) in [("=", Op::Eq), ("!=", Op::Ne), ("<>", Op::Ne), ("<=", Op::Le), (">=", Op::Ge), ("<", Op::Lt), (">", Op::Gt)] {
            if self.sym(s) {
                return Ok(Expr::Cmp(Box::new(l), op, Box::new(self.sum()?)));
            }
        }
        Ok(l)
    }
    fn sum(&mut self) -> Result<Expr> {
        let mut e = self.term()?;
        loop {
            let Some(op) = ['+', '-'].into_iter().find(|o| self.sym(&o.to_string())) else { return Ok(e) };
            e = Expr::Arith(Box::new(e), op, Box::new(self.term()?));
        }
    }
    /// Multiplication binds tighter than addition.
    fn term(&mut self) -> Result<Expr> {
        let mut e = self.atom()?;
        loop {
            let Some(op) = ['*', '/', '%'].into_iter().find(|o| self.sym(&o.to_string())) else { return Ok(e) };
            e = Expr::Arith(Box::new(e), op, Box::new(self.atom()?));
        }
    }
    fn atom(&mut self) -> Result<Expr> {
        let t = self.toks.get(self.pos).cloned().ok_or_else(|| anyhow!("unexpected end of expression"))?;
        self.pos += 1;
        Ok(match t {
            Tok::Num(n) => Expr::Lit(Value::Num(n)),
            Tok::Str(s) => Expr::Lit(Value::Text(s)),
            Tok::Sym("(") => {
                let e = self.or()?;
                if !self.sym(")") {
                    bail!("expected )");
                }
                e
            }
            Tok::Sym("-") => match self.atom()? {
                Expr::Lit(Value::Num(n)) => Expr::Lit(Value::Num(-n)),
                e => Expr::Arith(Box::new(Expr::Lit(Value::Num(0.0))), '-', Box::new(e)),
            },
            Tok::Ident(s) if s.eq_ignore_ascii_case("null") => Expr::Lit(Value::Null),
            Tok::Ident(s) if s.eq_ignore_ascii_case("if") && self.sym("(") => {
                let c = self.or()?;
                let a = if self.sym(",") { self.or()? } else { bail!("if() takes three arguments") };
                let e = if self.sym(",") { self.or()? } else { bail!("if() takes three arguments") };
                if !self.sym(")") {
                    bail!("expected ) after if(");
                }
                Expr::If(Box::new(c), Box::new(a), Box::new(e))
            }
            Tok::Ident(s) if s.eq_ignore_ascii_case("contains") && self.sym("(") => {
                let e = self.or()?;
                if !self.sym(",") {
                    bail!("contains takes a text and the part to look for");
                }
                let part = self.or()?;
                if !self.sym(")") {
                    bail!("missing `)` after contains");
                }
                Expr::Contains(Box::new(e), Box::new(part))
            }
            Tok::Ident(s) if s.eq_ignore_ascii_case("length") && self.sym("(") => {
                let e = self.or()?;
                if !self.sym(")") {
                    bail!("expected ) after length(");
                }
                Expr::Length(Box::new(e))
            }
            Tok::Ident(s) | Tok::Col(s) => {
                let i = self.columns.iter().position(|c| *c == s);
                Expr::Col(i.ok_or_else(|| anyhow!("unknown column `{s}` (have: {})", self.columns.join(", ")))?)
            }
            t => bail!("unexpected token {t:?}"),
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn filters() {
        let cols: Vec<String> = ["type", "subtype", "lanes"].map(String::from).to_vec();
        let row = [Value::Text("track".into()), Value::Null, Value::Num(2.0)];
        let ok = |s: &str| Expr::parse(s, &cols).unwrap().matches(&row);
        assert!(ok("type = 'track' and subtype is null"));
        assert!(ok("contains(type, 'rac')") && !ok("contains(type, 'road')") && !ok("contains(subtype, 'a')"));
        assert!(ok("type in ('road', 'track') and lanes > 1"));
        assert!(!ok("subtype = 'foot' or lanes >= 3"));
        assert!(!ok("subtype != 'foot'"), "NULL never compares true");
        assert!(ok("not (subtype is not null) and lanes % 2 = 0"));
        assert!(ok("if(lanes > 1, length(type), 0) = 5"));
        assert!(ok("1 + 2 * lanes = 5 and 10 - 4 / lanes = 8"), "multiplication binds tighter");
        // NULL is neither equal nor unequal, however the test is spelled.
        for e in ["subtype != 'foot'", "not (subtype = 'foot')", "not subtype = 'foot'", "subtype not in ('foot')", "subtype in ('foot')"] {
            assert!(!ok(e), "{e}");
        }
        assert!(!ok("not (subtype = 'x' or subtype = 'y')") && !ok("not (subtype = 'x' and lanes = 2)"));
        assert!(ok("subtype = 'x' or lanes = 2") && ok("not (subtype = 'x' and lanes = 3)"));
        assert!(ok("\"type\" = 'track' AND LENGTH(type) = 5 and 'it''s' = 'it''s'"));
        assert!(Expr::parse("typo = 1", &cols).is_err());
    }
}
