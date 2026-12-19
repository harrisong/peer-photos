import SwiftUI
import ImageIO

struct FaceOccurrence: Identifiable { var photo: Photo; var face: IndexedFace; var id: String { face.id } }
struct PersonGroup: Identifiable {
    var person: Person; var faces: [FaceOccurrence]; var id: String { person.id }
    var photos: [Photo] { var result: [String: Photo] = [:]; faces.forEach { result[$0.photo.id] = $0.photo }; return result.values.sorted { $0.info.takenAt > $1.info.takenAt } }
}
func personGroups(_ catalog: Catalog) -> [PersonGroup] {
    var groups: [String: [FaceOccurrence]] = [:]
    for photo in catalog.photos.values where photo.trashedAt == nil && !photo.archived {
        for face in photo.faceIndex?.faces ?? [] where photo.faceIndex?.status != "pending" || face.manual { groups[face.personId, default: []].append(FaceOccurrence(photo: photo, face: face)) }
    }
    return groups.compactMap { id, faces in catalog.people?[id].map { PersonGroup(person: $0, faces: faces) } }.sorted {
        if $0.person.name.isEmpty != $1.person.name.isEmpty { return !$0.person.name.isEmpty }
        return $0.person.name == $1.person.name ? $0.person.createdAt < $1.person.createdAt : $0.person.name.localizedStandardCompare($1.person.name) == .orderedAscending
    }
}

struct FacePortrait: View {
    @EnvironmentObject var library: Library
    let occurrence: FaceOccurrence
    @State private var image: UIImage?
    var body: some View {
        Group { if let image { Image(uiImage: image).resizable().scaledToFill() } else { Image(systemName: "person.crop.circle.fill").resizable().foregroundStyle(.secondary) } }
            .clipShape(Circle()).task(id: occurrence.id) {
                let url = library.thumbnail(occurrence.photo.id); let box = occurrence.face.box
                image = await Task.detached(priority: .utility) {
                    guard let source = CGImageSourceCreateWithURL(url as CFURL, nil), let image = CGImageSourceCreateThumbnailAtIndex(source, 0, [kCGImageSourceCreateThumbnailFromImageAlways: true, kCGImageSourceThumbnailMaxPixelSize: 500, kCGImageSourceCreateThumbnailWithTransform: true] as CFDictionary), let cropped = image.cropping(to: CGRect(x: box.x * Double(image.width), y: box.y * Double(image.height), width: box.width * Double(image.width), height: box.height * Double(image.height))) else { return nil as UIImage? }
                    return UIImage(cgImage: cropped)
                }.value
            }
    }
}

struct PeopleView: View {
    @EnvironmentObject var library: Library
    @State private var query = ""
    private var groups: [PersonGroup] { personGroups(library.catalog).filter { query.isEmpty || $0.person.name.localizedCaseInsensitiveContains(query) } }
    private var pending: Int { library.catalog.photos.values.filter { $0.trashedAt == nil && $0.insights?.faces.isEmpty == false && ($0.faceIndex == nil || $0.faceIndex?.status == "pending") }.count }
    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 18) {
                if pending > 0 { Text("Grouping faces · \(pending) photos remaining").font(.custom("Manrope-Regular", size: 12, relativeTo: .caption)) }
                LazyVGrid(columns: [GridItem(.adaptive(minimum: 130), spacing: 18)], spacing: 24) {
                    ForEach(groups) { group in NavigationLink { PersonDetailView(personID: group.id) } label: {
                        VStack(spacing: 8) { FacePortrait(occurrence: group.faces[0]).frame(width: 100, height: 100); Text(group.person.name.isEmpty ? "Unnamed person" : group.person.name).foregroundStyle(.primary); Text("\(group.photos.count) photos").font(.custom("Manrope-Regular", size: 12, relativeTo: .caption)).foregroundStyle(.secondary) }
                    } }
                }
                if groups.isEmpty && pending == 0 { ContentUnavailableView("No people found yet", systemImage: "face.smiling") }
            }.padding()
        }.navigationTitle("People").searchable(text: $query, prompt: "Search people")
        .task {
            let repository = library
            guard repository.snapshot.peopleDeduplicated != true else { return }
            await Task.detached(priority: .utility) {
                try? repository.edit { state in
                    if state.peopleDeduplicated != true { People.consolidateDuplicates(&state); state.peopleDeduplicated = true }
                }
            }.value
        }
    }
}

struct PersonDetailView: View {
    @EnvironmentObject var library: Library
    @Environment(\.dismiss) private var dismiss
    let personID: String
    @State private var naming = false; @State private var merging = false; @State private var viewing: PhotoSelection?
    private var group: PersonGroup? { personGroups(library.catalog).first { $0.id == personID } }
    var body: some View {
        ScrollView {
            if let group {
                VStack(spacing: 16) {
                    FacePortrait(occurrence: group.faces[0]).frame(width: 110, height: 110)
                    Text("\(group.photos.count) photos").foregroundStyle(.secondary)
                    HStack { Button(group.person.name.isEmpty ? "Name person" : "Rename person") { naming = true }; Button("Merge people") { merging = true } }.buttonStyle(.bordered)
                    LazyVGrid(columns: [GridItem(.adaptive(minimum: 105), spacing: 3)], spacing: 3) {
                        ForEach(group.photos) { photo in Button { viewing = PhotoSelection(id: photo.id, ids: group.photos.map(\.id)) } label: { PhotoTile(photo: photo).aspectRatio(1, contentMode: .fit) }.buttonStyle(.plain) }
                    }
                }.padding()
            } else { ContentUnavailableView("This group has no visible photos", systemImage: "person.crop.circle", description: Text("Return to People to choose another group.")) }
        }
        .navigationTitle(group?.person.name.isEmpty == false ? group!.person.name : "Unnamed person")
        .sheet(isPresented: $naming) { PersonEditor(personID: personID) }
        .sheet(isPresented: $merging) { MergePeopleView(source: personID) { merging = false; dismiss() } }
        .fullScreenCover(item: $viewing) { PhotoViewer(selection: $0, albumID: nil) }
    }
}

struct PersonEditor: View {
    @EnvironmentObject var library: Library
    @Environment(\.dismiss) private var dismiss
    let personID: String
    var photoID: String? = nil; var faceID: String? = nil
    @State private var name = ""; @State private var target = ""; @State private var error: String?; @State private var busy = false
    private func perform(_ action: @escaping () throws -> Void) { busy = true; Task { do { try await Task.detached { try action() }.value; dismiss() } catch { self.error = error.localizedDescription }; busy = false } }
    var body: some View {
        NavigationStack {
            Form {
                Section { TextField("Person name", text: $name); Text("The name applies to this person's group and local photo search.").font(.custom("Manrope-Regular", size: 13, relativeTo: .footnote)).foregroundStyle(.secondary) }
                if let photoID, let faceID {
                    Section("Wrong match?") {
                        Picker("Move face to", selection: $target) { Text("Choose a different person").tag(""); ForEach((library.catalog.people ?? [:]).values.filter { $0.id != personID }.sorted { $0.name < $1.name }) { person in Text(person.name.isEmpty ? "Unnamed person" : person.name).tag(person.id) } }
                        Button("Move face") { let selected = target; perform { try library.assignFace(photoID, faceID: faceID, personID: selected) } }.disabled(target.isEmpty || busy)
                        Button("This is someone else") { perform { try library.assignFace(photoID, faceID: faceID, personID: nil) } }.disabled(busy)
                    }
                }
            }
            .navigationTitle("Name this person").navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }; ToolbarItem(placement: .confirmationAction) { Button("Save name") { let value = name; perform { try library.renamePerson(personID, name: value) } }.disabled(busy || name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty) } }
            .onAppear { name = library.catalog.people?[personID]?.name ?? "" }.errorAlert($error)
        }
    }
}

struct MergePeopleView: View {
    @EnvironmentObject var library: Library
    @Environment(\.dismiss) private var dismiss
    let source: String; let merged: () -> Void
    @State private var target = ""; @State private var error: String?
    var body: some View {
        NavigationStack { Form {
            Text("Move this person's faces into the selected group. The selected name is kept.")
            Picker("Keep this person", selection: $target) { Text("Choose a person").tag(""); ForEach(personGroups(library.catalog).filter { $0.id != source }) { group in Text("\(group.person.name.isEmpty ? "Unnamed person" : group.person.name) · \(group.photos.count) photos").tag(group.id) } }
        }.navigationTitle("Merge people").toolbar {
            ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
            ToolbarItem(placement: .confirmationAction) { Button("Merge groups") { let selected = target; let store = library; let from = source; Task { do { try await Task.detached { try store.mergePeople(from, target: selected) }.value; merged(); dismiss() } catch { self.error = error.localizedDescription } } }.disabled(target.isEmpty) }
        }.errorAlert($error) }
    }
}

struct FacePeopleStrip: View {
    @EnvironmentObject var library: Library
    let photo: Photo
    @State private var editing: IndexedFace?; @State private var error: String?
    var body: some View {
        if photo.insights?.faces.isEmpty == false {
            VStack(alignment: .leading, spacing: 6) {
                HStack { Text("People in this photo").font(.custom("Manrope-Bold", size: 12, relativeTo: .caption)); Spacer(); if photo.faceIndex == nil || photo.faceIndex?.status == "pending" { Text("Matching locally…").font(.custom("Manrope-Regular", size: 12, relativeTo: .caption)) } }
                ScrollView(.horizontal) { HStack(spacing: 12) { ForEach(photo.faceIndex?.faces ?? []) { face in
                    Button { editing = face } label: { HStack { FacePortrait(occurrence: FaceOccurrence(photo: photo, face: face)).frame(width: 34, height: 34); Text(library.catalog.people?[face.personId]?.name.isEmpty == false ? library.catalog.people![face.personId]!.name : "Add name").font(.custom("Manrope-Regular", size: 12, relativeTo: .caption)) } }.buttonStyle(.bordered)
                } } }
                if photo.faceIndex?.error != nil { Button("Retry face matching") { do { try library.retryFaces(photo.id) } catch { self.error = error.localizedDescription } }.font(.custom("Manrope-Regular", size: 12, relativeTo: .caption)) }
            }.padding(.horizontal).padding(.vertical, 6)
                .sheet(item: $editing) { face in PersonEditor(personID: face.personId, photoID: photo.id, faceID: face.id) }
                .errorAlert($error)
        }
    }
}
