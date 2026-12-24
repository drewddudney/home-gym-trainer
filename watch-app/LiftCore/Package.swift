// swift-tools-version: 5.9
import PackageDescription

let package = Package(
    name: "LiftCore",
    platforms: [.watchOS(.v10), .macOS(.v13)],
    products: [.library(name: "LiftCore", targets: ["LiftCore"])],
    targets: [.target(name: "LiftCore"), .testTarget(name: "LiftCoreTests", dependencies: ["LiftCore"])]
)
