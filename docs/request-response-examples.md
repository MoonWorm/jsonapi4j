---
title: "Request/Response Examples"
permalink: /request-response-examples/
---

The request links run against the live demo of the [sample app](https://github.com/MoonWorm/jsonapi4j/tree/main/examples) at [`https://demo.api4.pro/jsonapi`](https://demo.api4.pro/jsonapi). Citizenships are access-controlled: only their owner, with the `users.citizenships.read` scope, can read them. A link opened in a browser carries no identity, so the response leaves the data out and says why under `meta.accessControl`. To get the responses shown below, run the `curl` command under each link, which sends the identity as [request headers](/principal-resolution/).

#### Fetch a User's Citizenship Relationships

Request: [/users/1/relationships/citizenships](https://demo.api4.pro/jsonapi/users/1/relationships/citizenships)

```bash
curl https://demo.api4.pro/jsonapi/users/1/relationships/citizenships \
  -H "X-Authenticated-User-Id: 1" \
  -H "X-Authenticated-User-Granted-Scopes: users.citizenships.read"
```

Response:
```json
{
  "data": [
    {
      "id": "NO",
      "type": "countries"
    },
    {
      "id": "FI",
      "type": "countries"
    }
  ],
  "links": {
    "self": "/users/1/relationships/citizenships",
    "first": "/users/1/relationships/citizenships",
    "next": "/users/1/relationships/citizenships?page%5Bcursor%5D=DoJu",
    "related:countries": {
        "href": "/countries?filter[id]=FI,NO",
        "meta": {
          "ids": ["FI", "NO"]
        }
    }
  },
  "meta": {
    "pagination.nextCursor": "DoJu"
  }
}
```

It's worth noting that each relationship has its own pagination. The link to the next page can be found in the response under `links` -> `next`.

For example, to fetch the second page of a user's citizenships relationship, try:
[/users/1/relationships/citizenships?page[cursor]=DoJu](https://demo.api4.pro/jsonapi/users/1/relationships/citizenships?page%5Bcursor%5D=DoJu)

```bash
curl "https://demo.api4.pro/jsonapi/users/1/relationships/citizenships?page%5Bcursor%5D=DoJu" \
  -H "X-Authenticated-User-Id: 1" \
  -H "X-Authenticated-User-Granted-Scopes: users.citizenships.read"
```

#### Fetch a User's Citizenship Relationships Along with Corresponding Country Resources

Request: [/users/1/relationships/citizenships?include=citizenships](https://demo.api4.pro/jsonapi/users/1/relationships/citizenships?include=citizenships)

```bash
curl "https://demo.api4.pro/jsonapi/users/1/relationships/citizenships?include=citizenships" \
  -H "X-Authenticated-User-Id: 1" \
  -H "X-Authenticated-User-Granted-Scopes: users.citizenships.read"
```

Response:

```json
{
  "data": [
    {
      "id": "NO",
      "type": "countries"
    },
    {
      "id": "FI",
      "type": "countries"
    }
  ],
  "links": {
    "self": "/users/1/relationships/citizenships?include=citizenships",
    "first": "/users/1/relationships/citizenships?include=citizenships",
    "next": "/users/1/relationships/citizenships?include=citizenships&page%5Bcursor%5D=DoJu",
    "related:countries": {
        "href": "/countries?filter[id]=FI,NO",
        "meta": {
          "ids": ["FI", "NO"]
        }
    }
  },
  "meta": {
    "pagination.nextCursor": "DoJu"
  },
  "included": [
    {
      "attributes": {
        "name": "Norway",
        "region": "Europe"
      },
      "links": {
        "self": "/countries/NO"
      },
      "id": "NO",
      "type": "countries"
    },
    {
      "attributes": {
        "name": "Finland",
        "region": "Europe"
      },
      "links": {
        "self": "/countries/FI"
      },
      "id": "FI",
      "type": "countries"
    }
  ]
}
```

#### Fetch Multiple Countries by IDs

Request: [/countries?filter[id]=US,NO](https://demo.api4.pro/jsonapi/countries?filter[id]=US,NO)

Response:
```json
{
"data": [
    {
      "attributes": {
        "name": "Norway",
        "region": "Europe"
      },
      "links": {
        "self": "/countries/NO"
      },
      "id": "NO",
      "type": "countries"
    },
    {
      "attributes": {
        "name": "United States",
        "region": "Americas"
      },
      "links": {
        "self": "/countries/US"
      },
      "id": "US",
      "type": "countries"
    }
  ],
  "links": {
    "self": "/countries?filter%5Bid%5D=US%2CNO"
  }
}
```

#### Fetch a Page of Users with Citizenship Linkage Objects and Resolved Country Resources

Request: [/users?include=citizenships](https://demo.api4.pro/jsonapi/users?include=citizenships)

```bash
curl "https://demo.api4.pro/jsonapi/users?include=citizenships" \
  -H "X-Authenticated-User-Id: 1" \
  -H "X-Authenticated-User-Granted-Scopes: users.citizenships.read"
```

The caller is user 1, so only user 1's citizenships are resolved and included. User 2's are withheld,
and so are the sensitive attributes of both users, which need the `users.sensitive.read` scope.
`meta.accessControl` lists what was left out and why.

Response:
```json
{
  "links": {
    "self": "/users?include=citizenships",
    "first": "/users?include=citizenships",
    "next": "/users?include=citizenships&page%5Bcursor%5D=DoJu"
  },
  "meta": {
    "pagination.nextCursor": "DoJu",
    "accessControl": {
      "anonymized": true
    }
  },
  "data": [
    {
      "id": "1",
      "type": "users",
      "attributes": {
        "fullName": "John Doe",
        "email": "john@doe.com",
        "addresses": [
          {
            "city": "Oslo"
          }
        ]
      },
      "relationships": {
        "citizenships": {
          "links": {
            "self": "/users/1/relationships/citizenships",
            "first": "/users/1/relationships/citizenships",
            "related:countries": {
              "href": "/countries?filter[id]=FI,NO,US",
              "meta": {
                "ids": [
                  "FI",
                  "NO",
                  "US"
                ]
              }
            }
          },
          "meta": {
            "pagination.totalItems": 3
          },
          "data": [
            {
              "id": "NO",
              "type": "countries"
            },
            {
              "id": "FI",
              "type": "countries"
            },
            {
              "id": "US",
              "type": "countries"
            }
          ]
        },
        "placeOfBirth": {
          "links": {
            "self": "/users/1/relationships/placeOfBirth"
          }
        },
        "relatives": {
          "links": {
            "self": "/users/1/relationships/relatives"
          }
        }
      },
      "links": {
        "self": "/users/1"
      },
      "meta": {
        "accessControl": {
          "anonymized": true,
          "fields": [
            {
              "path": "meta",
              "reason": "INSUFFICIENT_ENTITLEMENTS"
            },
            {
              "path": "attributes.creditCardNumber",
              "reason": "INSUFFICIENT_SCOPES"
            },
            {
              "path": "attributes.addresses[0].zip",
              "reason": "INSUFFICIENT_SCOPES"
            },
            {
              "path": "attributes.addresses[0].doorCode",
              "reason": "INSUFFICIENT_SCOPES"
            }
          ]
        }
      }
    },
    {
      "id": "2",
      "type": "users",
      "attributes": {
        "fullName": "Jane Doe",
        "email": "jane@doe.com",
        "addresses": [
          {
            "city": "Bergen"
          }
        ]
      },
      "relationships": {
        "citizenships": {
          "links": {
            "self": "/users/2/relationships/citizenships"
          },
          "meta": {
            "accessControl": {
              "anonymized": true
            }
          }
        },
        "placeOfBirth": {
          "links": {
            "self": "/users/2/relationships/placeOfBirth"
          }
        },
        "relatives": {
          "links": {
            "self": "/users/2/relationships/relatives"
          }
        }
      },
      "links": {
        "self": "/users/2"
      },
      "meta": {
        "accessControl": {
          "anonymized": true,
          "fields": [
            {
              "path": "meta",
              "reason": "INSUFFICIENT_ENTITLEMENTS"
            },
            {
              "path": "attributes.creditCardNumber",
              "reason": "INSUFFICIENT_SCOPES"
            },
            {
              "path": "attributes.addresses[0].zip",
              "reason": "INSUFFICIENT_SCOPES"
            },
            {
              "path": "attributes.addresses[0].doorCode",
              "reason": "INSUFFICIENT_SCOPES"
            }
          ]
        }
      }
    }
  ],
  "included": [
    {
      "id": "FI",
      "type": "countries",
      "attributes": {
        "name": "Finland",
        "region": "Europe"
      },
      "relationships": {
        "currencies": {
          "links": {
            "self": "/countries/FI/relationships/currencies"
          }
        }
      },
      "links": {
        "self": "/countries/FI"
      }
    },
    {
      "id": "NO",
      "type": "countries",
      "attributes": {
        "name": "Norway",
        "region": "Europe"
      },
      "relationships": {
        "currencies": {
          "links": {
            "self": "/countries/NO/relationships/currencies"
          }
        }
      },
      "links": {
        "self": "/countries/NO"
      }
    },
    {
      "id": "US",
      "type": "countries",
      "attributes": {
        "name": "United States",
        "region": "Americas"
      },
      "relationships": {
        "currencies": {
          "links": {
            "self": "/countries/US/relationships/currencies"
          }
        }
      },
      "links": {
        "self": "/countries/US"
      }
    }
  ]
}
```
