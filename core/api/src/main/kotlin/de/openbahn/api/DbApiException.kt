package de.openbahn.api

class DbApiException(val errorCode: String, val retryAfter: String? = null) : Exception("Deutsche Bahn API error: $errorCode")
