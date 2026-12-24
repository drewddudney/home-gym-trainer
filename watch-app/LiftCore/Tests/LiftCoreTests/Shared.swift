import XCTest

/// The trainer app's own test data. Its tests hold the Java side to it, these hold the watch to it.
struct Shared: Decodable {
    struct Characteristic: Decodable { let id: String; let properties: Int; let tells: Bool }
    struct Picture: Decodable {
        let move, title, artist: String
        let people, turn, mode, rest, watches: Int
        let weight, low, high, restLeft: Double
        let open, paused, lifting, on, mayChange, known, bar, loaded, playing, phone, frozen: Bool
    }
    struct Step: Decodable {
        let t, t2: Double?
        let shown: Picture?
        let state, live, text, live2: String?
        let cue: [Int]?
        let told: [Told]
        enum CodingKeys: String, CodingKey { case t, t2, shown = "in", state, live, text, live2, cue, told }
    }
    struct Told: Decodable {
        let digit: Int, bytes: String
        init(from decoder: Decoder) throws {
            var row = try decoder.unkeyedContainer()
            digit = try row.decode(Int.self); bytes = try row.decode(String.self)
        }
    }
    struct Hello: Decodable {
        let wearer: Int, name: String
        init(from decoder: Decoder) throws {
            var row = try decoder.unkeyedContainer()
            wearer = try row.decode(Int.self); name = try row.decode(String.self)
        }
    }
    struct Sent: Decodable { let command, heart: [Int]?; let hello: Hello?; let bytes: String }

    let service: String
    let characteristics: [Characteristic]
    let steps: [Step]
    let on: [String: String]
    let sends: [Sent]
    let refusals: [String: Int]

    static func read() throws -> Shared {
        var folder = URL(fileURLWithPath: #filePath)
        for _ in 0..<5 { folder.deleteLastPathComponent() }     // watch-app/LiftCore/Tests/LiftCoreTests/Shared.swift
        let file = folder.appendingPathComponent("trainer-app/app/src/test/resources/watch.json")
        return try JSONDecoder().decode(Shared.self, from: Data(contentsOf: file))
    }

    static func bytes(_ hex: String) throws -> Data {
        var rest = hex[...]
        var bytes = Data()
        while !rest.isEmpty {
            bytes.append(try XCTUnwrap(UInt8(rest.prefix(2), radix: 16)))
            rest = rest.dropFirst(2)
        }
        return bytes
    }
}
