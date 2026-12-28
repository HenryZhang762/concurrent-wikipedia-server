
grammar WikiQuery;

@header {
    package fsft.wikipedia.grammar;
}

query
    : GET item (WHERE condition)? sortOrder? EOF
    ;

item
    : PAGE
    | AUTHOR
    | CATEGORY
    ;

condition
    : LPAREN condition AND condition RPAREN
    | LPAREN condition OR condition RPAREN
    | simpleCondition
    ;

simpleCondition
    : TITLE IS STRING
    | AUTHOR IS STRING
    | CATEGORY IS STRING
    ;

sortOrder
    : ASC
    | DESC
    ;

GET      : 'get';
PAGE     : 'page';
AUTHOR   : 'author';
CATEGORY : 'category';
WHERE    : 'where';
TITLE    : 'title';
IS       : 'is';
AND      : 'and';
OR       : 'or';
ASC      : 'asc';
DESC     : 'desc';
LPAREN   : '(';
RPAREN   : ')';

STRING
    : '\'' (~['] | '\'' '\'')* '\''
    ;

IDENTIFIER
    : [a-zA-Z_][a-zA-Z_0-9]*
    ;

WS
    : [ \t\r\n]+ -> skip
    ;

ERROR_CHAR
    : .
    ;
