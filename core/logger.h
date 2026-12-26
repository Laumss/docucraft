#ifndef DOCUCRAFT_LOGGER_H_
#define DOCUCRAFT_LOGGER_H_

namespace docucraft {

enum class LogLevel { Debug, Info, Warn, Error };

struct Logger {
    virtual ~Logger() = default;
    virtual void log(LogLevel lvl, const char* tag, const char* msg) = 0;
};

class NullLogger : public Logger {
public:
    void log(LogLevel, const char*, const char*) override {}
};

}  // namespace docucraft

#endif  // DOCUCRAFT_LOGGER_H_
